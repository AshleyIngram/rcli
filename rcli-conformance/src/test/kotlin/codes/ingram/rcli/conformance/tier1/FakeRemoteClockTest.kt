package codes.ingram.rcli.conformance.tier1

import androidx.compose.remote.core.CalendarSystemClock
import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.RemoteClock
import androidx.compose.remote.core.SystemClock
import com.google.common.truth.Truth.assertThat
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TimeZone
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class FakeRemoteClockTest {
  @Test
  fun snapshot_fixedTimestampInSystemZone_matchesRemoteClockSystemFields() {
    // 2025-07-06T14:23:45.678Z (Sunday, July — exercises 1-based month, ISO dayOfWeek=7, summer
    // DST)
    val fixedMillis = Instant.parse("2025-07-06T14:23:45.678Z").toEpochMilli()
    val systemZone = ZoneId.of(RemoteClock.SYSTEM.getZoneId())
    val fakeClock = FakeRemoteClock(initialEpochMillis = fixedMillis, zoneId = systemZone)

    val actual = fakeClock.snapshot(fixedMillis)
    val expected = RemoteClock.SYSTEM.snapshot(fixedMillis)

    assertSnapshotsMatch(actual, expected)

    // Also verify Monday UTC semantics explicitly against CalendarSystemClock(UTC).
    val mondayUtcMillis = Instant.parse("2025-01-06T09:08:07.123Z").toEpochMilli()
    val utcFake = FakeRemoteClock(initialEpochMillis = mondayUtcMillis, zoneId = ZoneOffset.UTC)
    val utcCalendar = CalendarSystemClock(TimeZone.getTimeZone("UTC"))
    val utcActual = utcFake.snapshot(mondayUtcMillis)
    val utcExpected = utcCalendar.snapshot(mondayUtcMillis)

    assertSnapshotsMatch(utcActual, utcExpected)
    assertThat(utcActual.month).isEqualTo(1)
    assertThat(utcActual.dayOfWeek).isEqualTo(1)
    assertThat(utcActual.offsetSeconds).isEqualTo(0)
  }

  @Test
  fun snapshot_nonUtcZoneId_matchesUpstreamCalendarAndJavaClocks() {
    val zones = listOf(ZoneId.of("America/New_York"), ZoneId.of("Asia/Tokyo"))
    val timestamps =
      listOf(
        Instant.parse("2025-01-15T18:30:12.456Z").toEpochMilli(),
        Instant.parse("2025-07-15T18:30:12.456Z").toEpochMilli(),
      )

    for (zone in zones) {
      for (ts in timestamps) {
        val fake = FakeRemoteClock(initialEpochMillis = ts, zoneId = zone)
        val upstreamCalendar = CalendarSystemClock(TimeZone.getTimeZone(zone))
        val upstreamJava = SystemClock(Clock.fixed(Instant.ofEpochMilli(ts), zone))

        val snapshot = fake.snapshot(ts)
        assertThat(fake.zoneId).isEqualTo(zone.id)
        assertSnapshotsMatch(snapshot, upstreamCalendar.snapshot(ts))
        assertSnapshotsMatch(snapshot, upstreamJava.snapshot(ts))
      }
    }

    // Negative control: same epoch instant in UTC vs America/New_York must differ in offset/hour.
    val winterTs = timestamps.first()
    val utcSnap = FakeRemoteClock(winterTs, ZoneOffset.UTC).snapshot(winterTs)
    val nySnap = FakeRemoteClock(winterTs, ZoneId.of("America/New_York")).snapshot(winterTs)
    assertThat(nySnap.offsetSeconds).isEqualTo(-18_000)
    assertThat(utcSnap.offsetSeconds).isNotEqualTo(nySnap.offsetSeconds)
    assertThat(utcSnap.hour).isNotEqualTo(nySnap.hour)
  }

  @Test
  fun advanceByMillis_positiveAndZeroDelta_updatesMillisNanoTimeAndSnapshot() {
    val startMillis = FakeRemoteClock.DEFAULT_EPOCH_MILLIS
    val clock = FakeRemoteClock(initialEpochMillis = startMillis)

    assertThat(clock.millis()).isEqualTo(startMillis)
    assertThat(clock.nanoTime()).isEqualTo(0L)

    clock.advanceByMillis(0L)
    assertThat(clock.millis()).isEqualTo(startMillis)
    assertThat(clock.nanoTime()).isEqualTo(0L)

    clock.advanceByMillis(65_250L)
    assertThat(clock.millis()).isEqualTo(startMillis + 65_250L)
    assertThat(clock.nanoTime()).isEqualTo(65_250_000_000L)

    val currentSnap = clock.snapshot(null)
    assertThat(currentSnap.minute).isEqualTo(1)
    assertThat(currentSnap.second).isEqualTo(5)
    assertThat(currentSnap.millisOfSecond).isEqualTo(250)

    // Explicit snapshot(millis) must not mutate the clock's current time.
    val overrideMillis = startMillis + 3_600_000L
    assertThat(clock.snapshot(overrideMillis).hour).isEqualTo(1)
    assertThat(clock.millis()).isEqualTo(startMillis + 65_250L)

    clock.setMillis(overrideMillis)
    assertThat(clock.millis()).isEqualTo(overrideMillis)
    assertThat(clock.nanoTime()).isEqualTo(3_600_000_000_000L)
    assertThat(clock.snapshot(null).hour).isEqualTo(1)
  }

  @Test
  fun advanceByMillis_negativeDelta_throwsIllegalArgument() {
    val startMillis = FakeRemoteClock.DEFAULT_EPOCH_MILLIS
    val clock = FakeRemoteClock(initialEpochMillis = startMillis)

    assertFailsWith<IllegalArgumentException> { clock.advanceByMillis(-1L) }
    assertThat(clock.millis()).isEqualTo(startMillis)
    assertThat(clock.nanoTime()).isEqualTo(0L)
  }

  @Test
  fun nanoTime_extremeTimestampOverflow_throwsArithmeticException() {
    val clock = FakeRemoteClock(initialEpochMillis = Long.MIN_VALUE + 5L)
    clock.setMillis(Long.MAX_VALUE - 4L)

    assertFailsWith<ArithmeticException> { clock.nanoTime() }

    // Negative control: normal elapsed delta succeeds without overflow.
    val validClock = FakeRemoteClock(initialEpochMillis = FakeRemoteClock.DEFAULT_EPOCH_MILLIS)
    validClock.setMillis(FakeRemoteClock.DEFAULT_EPOCH_MILLIS + 12_345L)
    assertThat(validClock.nanoTime()).isEqualTo(12_345_000_000L)
  }

  @Test
  fun setDocument_coreDocumentWithFakeClock_preservesDeterministicClock() {
    val clock = FakeRemoteClock(initialEpochMillis = FakeRemoteClock.DEFAULT_EPOCH_MILLIS)
    val context = ReferenceHeadlessRemoteContext(clock)
    val deterministicDoc = CoreDocument(clock)

    context.setDocument(deterministicDoc)
    assertThat(context.clock).isSameInstanceAs(clock)

    // Negative control: default CoreDocument() uses RemoteClock.SYSTEM and overwrites ctx.clock.
    val defaultDoc = CoreDocument()
    context.setDocument(defaultDoc)
    assertThat(context.clock).isSameInstanceAs(RemoteClock.SYSTEM)
    assertThat(context.clock).isNotSameInstanceAs(clock)
  }

  private fun assertSnapshotsMatch(
    actual: RemoteClock.TimeSnapshot,
    expected: RemoteClock.TimeSnapshot,
  ) {
    assertThat(actual.millis).isEqualTo(expected.millis)
    assertThat(actual.year).isEqualTo(expected.year)
    assertThat(actual.month).isEqualTo(expected.month)
    assertThat(actual.dayOfMonth).isEqualTo(expected.dayOfMonth)
    assertThat(actual.dayOfYear).isEqualTo(expected.dayOfYear)
    assertThat(actual.hour).isEqualTo(expected.hour)
    assertThat(actual.minute).isEqualTo(expected.minute)
    assertThat(actual.second).isEqualTo(expected.second)
    assertThat(actual.millisOfSecond).isEqualTo(expected.millisOfSecond)
    assertThat(actual.dayOfWeek).isEqualTo(expected.dayOfWeek)
    assertThat(actual.offsetSeconds).isEqualTo(expected.offsetSeconds)
    assertThat(actual.continuousSeconds).isEqualTo(expected.continuousSeconds)
    assertThat(actual.epochSeconds).isEqualTo(expected.epochSeconds)
    assertThat(actual.timeInSec).isEqualTo(expected.timeInSec)
    assertThat(actual.timeInMin).isEqualTo(expected.timeInMin)
  }
}
