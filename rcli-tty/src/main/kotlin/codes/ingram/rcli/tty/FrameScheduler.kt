package codes.ingram.rcli.tty

import codes.ingram.rcli.core.events.RenderResult

/**
 * Pure monotonic frame-pacing scheduler driving adaptive terminal rendering at zero idle CPU.
 *
 * Only elapsed durations (`now - lastRender`) are ever compared, never absolute deadlines, so
 * scheduling stays exact across `System.nanoTime()` wraparound. The scheduler performs no I/O and
 * owns no threads; callers poll [nextDelayMs] and block for at most the returned duration.
 */
class FrameScheduler
internal constructor(
  targetFps: Int,
  private val clockNanos: () -> Long,
) {
  /** Creates a scheduler capped at [targetFps] (`1..MAX_TARGET_FPS`) using `System.nanoTime()`. */
  constructor(targetFps: Int = DEFAULT_STANDARD_FPS) : this(targetFps, System::nanoTime)

  /** Current maximum frame rate in frames per second (`1..MAX_TARGET_FPS`). */
  var targetFps: Int = validateFps(targetFps)
    private set

  /** Minimum interval in nanoseconds between paced frames for the current [targetFps]. */
  val frameIntervalNanos: Long
    get() = NANOS_PER_SECOND / targetFps

  /** Whether a repaint is pending via [markDirty] or the initial/[reset] state. */
  val isDirty: Boolean
    get() = dirty

  private var hasRenderedFrame: Boolean = false
  private var frameInProgress: Boolean = false
  private var currentFrameStartNanos: Long = 0L
  private var lastRenderNanos: Long = 0L
  private var dirty: Boolean = true
  private var immediateDirty: Boolean = true
  private var scheduledWakeMs: Long? = null

  /** Updates [targetFps] (`1..MAX_TARGET_FPS`); takes effect for any already scheduled wake. */
  fun setTargetFps(fps: Int) {
    targetFps = validateFps(fps)
  }

  /**
   * Requests a repaint, overriding any longer scheduled `wakeIn` timer.
   *
   * When [immediate] is `true`, [nextDelayMs] returns `0L` even inside the current
   * [frameIntervalNanos] window (discrete input, resize, document swap). When `false`, renders are
   * coalesced and paced to [frameIntervalNanos] since the last frame start (e.g. drag storms).
   */
  fun markDirty(immediate: Boolean = false) {
    dirty = true
    if (immediate) immediateDirty = true
  }

  /**
   * Begins a render pass at [nowNanos], clearing pending dirty/wake state so that [markDirty] calls
   * made while the frame renders survive [finishFrame].
   */
  fun beginFrame(nowNanos: Long = clockNanos()) {
    frameInProgress = true
    currentFrameStartNanos = nowNanos
    dirty = false
    immediateDirty = false
    scheduledWakeMs = null
  }

  /**
   * Records [result] for a frame started at [frameStartNanos] and schedules the next wake: `null`
   * (idle) when no repaint is requested, otherwise at least one [frameIntervalNanos] after the
   * frame start. Without a prior [beginFrame], pending dirty state is cleared here instead.
   */
  fun finishFrame(
    result: RenderResult,
    frameStartNanos: Long = if (frameInProgress) currentFrameStartNanos else clockNanos(),
  ) {
    if (!frameInProgress) {
      dirty = false
      immediateDirty = false
    }
    frameInProgress = false
    hasRenderedFrame = true
    lastRenderNanos = frameStartNanos
    scheduledWakeMs =
      when {
        result.nextWakeDelayMs != null -> result.nextWakeDelayMs
        result.needsRepaint -> 0L
        else -> null
      }
  }

  /**
   * Returns milliseconds until the next frame should render at [nowNanos]: `null` when idle (block
   * indefinitely), `0L` to render now, or `>= 1L` (ceiling of the remaining nanoseconds, so callers
   * never wake early and spin).
   */
  fun nextDelayMs(nowNanos: Long = clockNanos()): Long? {
    if (dirty && (!hasRenderedFrame || immediateDirty)) return 0L
    val wakeMs = scheduledWakeMs
    val targetDelayNanos =
      when {
        dirty -> frameIntervalNanos
        wakeMs != null -> maxOf(clampMillisToNanos(wakeMs), frameIntervalNanos)
        else -> return null
      }
    // Two's-complement subtraction is exact across wraparound; a clock that appears to run
    // backwards is treated as zero elapsed time.
    val elapsedNanos = (nowNanos - lastRenderNanos).coerceAtLeast(0L)
    val remainingNanos = targetDelayNanos - elapsedNanos
    return if (remainingNanos <= 0L) 0L else (remainingNanos - 1L) / NANOS_PER_MILLI + 1L
  }

  /** Returns `true` iff a frame should render immediately at [nowNanos]. */
  fun shouldRender(nowNanos: Long = clockNanos()): Boolean = nextDelayMs(nowNanos) == 0L

  /**
   * Restores the initial state: no frame rendered yet and an immediate repaint pending. A frame
   * already begun is left in flight, so its [finishFrame] cannot clear the pending repaint.
   */
  fun reset() {
    hasRenderedFrame = false
    lastRenderNanos = 0L
    dirty = true
    immediateDirty = true
    scheduledWakeMs = null
  }

  companion object {
    /** Default target FPS for standard VT/ANSI profiles. */
    const val DEFAULT_STANDARD_FPS: Int = 30

    /** Default target FPS for inline-graphics (Kitty) profiles. */
    const val DEFAULT_KITTY_FPS: Int = 60

    /** Upper bound on supported target FPS. */
    const val MAX_TARGET_FPS: Int = 1000

    private const val NANOS_PER_MILLI: Long = 1_000_000L
    private const val NANOS_PER_SECOND: Long = 1_000_000_000L

    /** Caps wake delays (~53 days) so millisecond-to-nanosecond conversion cannot overflow. */
    private const val MAX_DELAY_MS: Long = Long.MAX_VALUE / (2L * NANOS_PER_MILLI)

    private fun validateFps(fps: Int): Int {
      require(fps in 1..MAX_TARGET_FPS) { "targetFps must be in 1..$MAX_TARGET_FPS, was $fps" }
      return fps
    }

    private fun clampMillisToNanos(delayMs: Long): Long =
      delayMs.coerceIn(0L, MAX_DELAY_MS) * NANOS_PER_MILLI
  }
}
