package codes.ingram.rcli.lib

import androidx.compose.remote.core.RemoteClock

/** A clock that moves only when told to. */
internal class TestClock : RemoteClock by RemoteClock.SYSTEM {
  private var elapsedMillis = 0L

  fun advanceByMillis(millis: Long) {
    elapsedMillis += millis
  }

  override fun millis(): Long = START_MILLIS + elapsedMillis

  override fun nanoTime(): Long = elapsedMillis * 1_000_000

  override fun snapshot(millis: Long?): RemoteClock.TimeSnapshot =
    RemoteClock.SYSTEM.snapshot(millis ?: millis())

  private companion object {
    /** 2025-01-01T00:00:00Z. */
    const val START_MILLIS = 1_735_689_600_000L
  }
}
