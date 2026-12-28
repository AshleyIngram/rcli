package codes.ingram.rcli.tty

import codes.ingram.rcli.core.events.RenderResult
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.TerminalFrame
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class FrameSchedulerTest {
  private var clockNanos: Long = 0L

  /** 50 FPS gives a round 20 ms frame interval. */
  private fun scheduler(fps: Int = 50): FrameScheduler = FrameScheduler(fps) { clockNanos }

  /** Renders one frame starting at [startMs] that reports [result]. */
  private fun FrameScheduler.render(startMs: Long, result: RenderResult = IDLE) {
    beginFrame(ms(startMs))
    finishFrame(result)
  }

  @Test
  fun constructor_fpsOutsideRange_throwsIllegalArgument() {
    assertFailsWith<IllegalArgumentException> { FrameScheduler(0) }
    assertFailsWith<IllegalArgumentException> { FrameScheduler(FrameScheduler.MAX_TARGET_FPS + 1) }
  }

  @Test
  fun constructor_fpsAtRangeBounds_derivesFrameInterval() {
    assertThat(FrameScheduler(1).frameIntervalNanos).isEqualTo(1_000_000_000L)
    assertThat(FrameScheduler(FrameScheduler.MAX_TARGET_FPS).frameIntervalNanos)
      .isEqualTo(1_000_000L)
  }

  @Test
  fun setTargetFps_outOfRange_throwsAndKeepsPreviousFps() {
    val scheduler = scheduler(fps = 50)

    assertFailsWith<IllegalArgumentException> { scheduler.setTargetFps(-1) }
    assertFailsWith<IllegalArgumentException> { scheduler.setTargetFps(1001) }

    assertThat(scheduler.targetFps).isEqualTo(50)
  }

  @Test
  fun nextDelayMs_freshScheduler_returnsZero() {
    val scheduler = scheduler()

    assertThat(scheduler.isDirty).isTrue()
    assertThat(scheduler.nextDelayMs(ms(0))).isEqualTo(0L)
  }

  @Test
  fun nextDelayMs_idleFrameThenTimePasses_returnsNullForever() {
    val scheduler = scheduler()
    scheduler.render(startMs = 0)

    assertThat(scheduler.isDirty).isFalse()
    assertThat(scheduler.nextDelayMs(ms(1))).isNull()
    assertThat(scheduler.nextDelayMs(ms(3_600_000))).isNull()
    assertThat(scheduler.shouldRender(ms(3_600_000))).isFalse()
  }

  @Test
  fun markDirty_immediateWithinFrameInterval_returnsZero() {
    val scheduler = scheduler()
    scheduler.render(startMs = 0)

    scheduler.markDirty(immediate = true)

    assertThat(scheduler.nextDelayMs(ms(1))).isEqualTo(0L)
  }

  @Test
  fun markDirty_coalescedWithinFrameInterval_waitsRemainingInterval() {
    val scheduler = scheduler()
    scheduler.render(startMs = 0)

    scheduler.markDirty()

    assertThat(scheduler.nextDelayMs(ms(5))).isEqualTo(15L)
    assertThat(scheduler.shouldRender(ms(19))).isFalse()
    assertThat(scheduler.shouldRender(ms(20))).isTrue()
  }

  @Test
  fun markDirty_coalescedAfterIdlePeriod_returnsZero() {
    val scheduler = scheduler()
    scheduler.render(startMs = 0)

    scheduler.markDirty()

    assertThat(scheduler.nextDelayMs(ms(500))).isEqualTo(0L)
  }

  @Test
  fun markDirty_burstEveryMillisecond_rendersOncePerFrameInterval() {
    val scheduler = scheduler()
    scheduler.render(startMs = 0)
    val renderTimesMs = mutableListOf<Long>()

    for (t in 1L..100L) {
      scheduler.markDirty()
      if (scheduler.shouldRender(ms(t))) {
        scheduler.render(startMs = t)
        renderTimesMs += t
      }
    }

    assertThat(renderTimesMs).containsExactly(20L, 40L, 60L, 80L, 100L).inOrder()
  }

  @Test
  fun finishFrame_continuousAnimation_pacedToFrameInterval() {
    val scheduler = scheduler()
    scheduler.render(startMs = 0, result = result(needsRepaint = true, wakeMs = 0L))

    assertThat(scheduler.nextDelayMs(ms(0))).isEqualTo(20L)
    assertThat(scheduler.nextDelayMs(ms(20))).isEqualTo(0L)
  }

  @Test
  fun finishFrame_repaintWithoutWakeDelay_pacedToFrameInterval() {
    val scheduler = scheduler()
    scheduler.render(startMs = 0, result = result(needsRepaint = true, wakeMs = null))

    assertThat(scheduler.nextDelayMs(ms(4))).isEqualTo(16L)
  }

  @Test
  fun finishFrame_wakeLongerThanInterval_honorsWakeDelay() {
    val scheduler = scheduler()
    scheduler.render(startMs = 0, result = result(needsRepaint = true, wakeMs = 500L))

    assertThat(scheduler.nextDelayMs(ms(100))).isEqualTo(400L)
    assertThat(scheduler.shouldRender(ms(499))).isFalse()
    assertThat(scheduler.shouldRender(ms(500))).isTrue()
  }

  @Test
  fun finishFrame_wakeShorterThanInterval_clampedToFrameInterval() {
    val scheduler = scheduler()
    scheduler.render(startMs = 0, result = result(needsRepaint = true, wakeMs = 5L))

    assertThat(scheduler.nextDelayMs(ms(5))).isEqualTo(15L)
  }

  @Test
  fun finishFrame_maximalWakeDelay_clampsWithoutOverflow() {
    val scheduler = scheduler()
    scheduler.render(startMs = 0, result = result(needsRepaint = true, wakeMs = Long.MAX_VALUE))

    assertThat(scheduler.nextDelayMs(ms(0))).isEqualTo(Long.MAX_VALUE / 2_000_000L)
  }

  @Test
  fun markDirty_duringLongWakeTimer_overridesWakeTimer() {
    val scheduler = scheduler()
    scheduler.render(startMs = 0, result = result(needsRepaint = true, wakeMs = 5_000L))

    scheduler.markDirty()

    assertThat(scheduler.nextDelayMs(ms(30))).isEqualTo(0L)
  }

  @Test
  fun nextDelayMs_subMillisecondRemaining_roundsUpToOneMs() {
    val scheduler = scheduler()
    scheduler.render(startMs = 0, result = result(needsRepaint = true, wakeMs = 0L))

    assertThat(scheduler.nextDelayMs(ms(20) - 1L)).isEqualTo(1L)
    assertThat(scheduler.nextDelayMs(ms(19))).isEqualTo(1L)
    assertThat(scheduler.nextDelayMs(ms(19) - 1L)).isEqualTo(2L)
  }

  @Test
  fun nextDelayMs_clockWrapsPastLongMaxValue_pacesByElapsedTime() {
    val scheduler = scheduler()
    val start = Long.MAX_VALUE - ms(5)
    scheduler.beginFrame(start)
    scheduler.finishFrame(result(needsRepaint = true, wakeMs = 0L))

    val wrappedNow = start + ms(10)
    assertThat(wrappedNow).isLessThan(start)
    assertThat(scheduler.nextDelayMs(wrappedNow)).isEqualTo(10L)
    assertThat(scheduler.nextDelayMs(start + ms(20))).isEqualTo(0L)
  }

  @Test
  fun markDirty_coalescedAcrossWraparound_waitsRemainingInterval() {
    val scheduler = scheduler()
    scheduler.beginFrame(Long.MAX_VALUE)
    scheduler.finishFrame(IDLE)
    assertThat(scheduler.nextDelayMs(Long.MIN_VALUE + ms(5))).isNull()

    scheduler.markDirty()

    // MIN_VALUE + 5 ms is exactly 5 ms + 1 ns after MAX_VALUE in two's-complement time.
    assertThat(scheduler.nextDelayMs(Long.MIN_VALUE + ms(5))).isEqualTo(15L)
    assertThat(scheduler.shouldRender(Long.MIN_VALUE + ms(20) - 1L)).isTrue()
  }

  @Test
  fun nextDelayMs_clockBehindLastFrame_waitsFullInterval() {
    val scheduler = scheduler()
    scheduler.render(startMs = 100)
    scheduler.markDirty()

    assertThat(scheduler.nextDelayMs(ms(90))).isEqualTo(20L)
  }

  @Test
  fun finishFrame_frameOverranInterval_nextFrameDueImmediately() {
    val scheduler = scheduler()
    scheduler.beginFrame(ms(0))
    clockNanos = ms(35)
    scheduler.finishFrame(result(needsRepaint = true, wakeMs = 0L))

    assertThat(scheduler.nextDelayMs(ms(35))).isEqualTo(0L)
  }

  @Test
  fun beginFrame_markDirtyDuringRender_survivesFinishFrame() {
    val scheduler = scheduler()
    scheduler.render(startMs = 0)

    scheduler.beginFrame(ms(100))
    scheduler.markDirty(immediate = true)
    scheduler.finishFrame(IDLE)

    assertThat(scheduler.isDirty).isTrue()
    assertThat(scheduler.nextDelayMs(ms(101))).isEqualTo(0L)
  }

  @Test
  fun finishFrame_withoutBeginFrame_clearsDirtyAndUsesClockAsFrameStart() {
    val scheduler = scheduler()
    scheduler.markDirty(immediate = true)
    clockNanos = ms(100)

    scheduler.finishFrame(result(needsRepaint = true, wakeMs = 0L))

    assertThat(scheduler.isDirty).isFalse()
    assertThat(scheduler.nextDelayMs(ms(110))).isEqualTo(10L)
  }

  @Test
  fun nextDelayMs_defaultArgument_readsInjectedClock() {
    val scheduler = scheduler()
    clockNanos = ms(0)
    scheduler.beginFrame()
    scheduler.finishFrame(result(needsRepaint = true, wakeMs = 0L))

    clockNanos = ms(8)

    assertThat(scheduler.nextDelayMs()).isEqualTo(12L)
  }

  @Test
  fun setTargetFps_duringScheduledAnimation_appliesNewInterval() {
    val scheduler = scheduler(fps = 50)
    scheduler.render(startMs = 0, result = result(needsRepaint = true, wakeMs = 0L))

    scheduler.setTargetFps(10)

    assertThat(scheduler.nextDelayMs(ms(20))).isEqualTo(80L)
  }

  @Test
  fun reset_afterIdleFrame_requestsImmediateRender() {
    val scheduler = scheduler()
    scheduler.render(startMs = 0, result = result(needsRepaint = true, wakeMs = 5_000L))

    scheduler.reset()

    assertThat(scheduler.isDirty).isTrue()
    assertThat(scheduler.nextDelayMs(ms(1))).isEqualTo(0L)
  }

  @Test
  fun reset_thenIdleFrame_dropsPreviousWakeTimer() {
    val scheduler = scheduler()
    scheduler.render(startMs = 0, result = result(needsRepaint = true, wakeMs = 5_000L))
    scheduler.reset()

    scheduler.render(startMs = 10)

    assertThat(scheduler.nextDelayMs(ms(6_000))).isNull()
  }

  @Test
  fun reset_duringFrame_survivesFinishFrame() {
    val scheduler = scheduler()
    scheduler.render(startMs = 0)

    scheduler.beginFrame(ms(100))
    scheduler.reset()
    scheduler.finishFrame(IDLE)

    assertThat(scheduler.isDirty).isTrue()
    assertThat(scheduler.nextDelayMs(ms(101))).isEqualTo(0L)
  }

  private companion object {
    private val FRAME = TerminalFrame(CellGrid(columns = 1, rows = 1).snapshot())
    private val IDLE = RenderResult(FRAME, needsRepaint = false, nextWakeDelayMs = null)

    private fun result(needsRepaint: Boolean, wakeMs: Long?): RenderResult =
      RenderResult(FRAME, needsRepaint = needsRepaint, nextWakeDelayMs = wakeMs)

    private fun ms(millis: Long): Long = millis * 1_000_000L

    private fun ms(millis: Int): Long = ms(millis.toLong())
  }
}
