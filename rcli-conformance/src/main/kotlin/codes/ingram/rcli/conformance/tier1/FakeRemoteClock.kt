package codes.ingram.rcli.conformance.tier1

import androidx.compose.remote.core.RemoteClock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

/**
 * Deterministic [RemoteClock] implementation for headless Tier 1/2 conformance testing.
 *
 * Snapshot fields match upstream `CalendarSystemClock` and `SystemClock` semantics (1-based month,
 * ISO-8601 Monday=1..Sunday=7 day-of-week, and zone offset in seconds). Pass the same instance to
 * both `CoreDocument(clock)` and [ReferenceHeadlessRemoteContext] because
 * `RemoteContext.setDocument` overwrites the context clock with `doc.getClock()`.
 */
class FakeRemoteClock(
  private val initialEpochMillis: Long = DEFAULT_EPOCH_MILLIS,
  private val zoneId: ZoneId = ZoneOffset.UTC,
) : RemoteClock {
  private var currentMillis: Long = initialEpochMillis

  /** Advances the clock forward by [deltaMs] milliseconds (must be non-negative). */
  fun advanceByMillis(deltaMs: Long) {
    require(deltaMs >= 0L) { "deltaMs must be non-negative, was $deltaMs" }
    currentMillis = Math.addExact(currentMillis, deltaMs)
  }

  /** Sets the clock directly to [epochMillis] milliseconds since the Unix epoch. */
  fun setMillis(epochMillis: Long) {
    currentMillis = epochMillis
  }

  override fun millis(): Long = currentMillis

  override fun nanoTime(): Long =
    Math.multiplyExact(Math.subtractExact(currentMillis, initialEpochMillis), NANOS_PER_MILLI)

  override fun getZoneId(): String = zoneId.id

  override fun snapshot(millis: Long?): RemoteClock.TimeSnapshot {
    val targetMillis = millis ?: currentMillis
    return FixedTimeSnapshot(
      targetMillis,
      ZonedDateTime.ofInstant(Instant.ofEpochMilli(targetMillis), zoneId),
    )
  }

  private class FixedTimeSnapshot(
    private val epochMillis: Long,
    private val zdt: ZonedDateTime,
  ) : RemoteClock.TimeSnapshot {
    override fun getMillis(): Long = epochMillis

    override fun getYear(): Int = zdt.year

    override fun getMonth(): Int = zdt.monthValue

    override fun getDayOfMonth(): Int = zdt.dayOfMonth

    override fun getDayOfYear(): Int = zdt.dayOfYear

    override fun getHour(): Int = zdt.hour

    override fun getMinute(): Int = zdt.minute

    override fun getSecond(): Int = zdt.second

    override fun getMillisOfSecond(): Int = zdt.nano / NANOS_PER_MILLI_INT

    override fun getDayOfWeek(): Int = zdt.dayOfWeek.value

    override fun getOffsetSeconds(): Int = zdt.offset.totalSeconds
  }

  companion object {
    /** Fixed default epoch timestamp: `2025-01-01T00:00:00Z`. */
    const val DEFAULT_EPOCH_MILLIS: Long = 1_735_689_600_000L
    private const val NANOS_PER_MILLI: Long = 1_000_000L
    private const val NANOS_PER_MILLI_INT: Int = 1_000_000
  }
}
