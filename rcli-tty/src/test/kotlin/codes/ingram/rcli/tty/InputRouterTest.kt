package codes.ingram.rcli.tty

import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.RcProfiles
import androidx.compose.remote.core.WireBuffer
import androidx.compose.remote.core.operations.Header
import androidx.compose.remote.core.operations.TextData
import androidx.compose.remote.core.operations.layout.ClickModifierOperation
import androidx.compose.remote.core.operations.layout.ContainerEnd
import androidx.compose.remote.core.operations.layout.LayoutComponentContent
import androidx.compose.remote.core.operations.layout.PropertyBundleModifierOperation
import androidx.compose.remote.core.operations.layout.RootLayoutComponent
import androidx.compose.remote.core.operations.layout.managers.BoxLayout
import androidx.compose.remote.core.operations.layout.managers.ColumnLayout
import androidx.compose.remote.core.operations.layout.managers.TextInputLayout
import androidx.compose.remote.core.operations.layout.modifiers.HeightModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.HostActionOperation
import androidx.compose.remote.core.operations.layout.modifiers.WidthModifierOperation
import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.KeyEventType
import codes.ingram.rcli.core.events.KeyModifiers
import codes.ingram.rcli.core.events.MouseButton
import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import java.io.IOError
import java.io.IOException
import java.io.UncheckedIOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class InputRouterTest {
  @Test
  fun constructor_nonPositiveEscapeTimeout_throwsIllegalArgument() {
    val backend = FakeClockBackend()
    assertFailsWith<IllegalArgumentException> { InputRouter(backend, escapeTimeoutMs = 0L) }
    assertFailsWith<IllegalArgumentException> { InputRouter(backend, escapeTimeoutMs = -1L) }
    assertFailsWith<IllegalArgumentException> { InputRouter(backend, escapeTimeoutMs = -50L) }
    // Validation must fail before registering any signal handlers.
    assertThat(backend.activeSignalCount(TerminalSignal.INT)).isEqualTo(0)
    assertThat(backend.activeSignalCount(TerminalSignal.WINCH)).isEqualTo(0)

    // Positive control: escapeTimeoutMs == 1L registers handlers and closes cleanly.
    InputRouter(backend, escapeTimeoutMs = 1L).use {
      assertThat(backend.activeSignalCount(TerminalSignal.INT)).isEqualTo(1)
      assertThat(backend.activeSignalCount(TerminalSignal.WINCH)).isEqualTo(1)
    }
  }

  @Test
  fun poll_negativeTimeoutOrClosedRouter_throwsExpectedException() {
    val backend = FakeClockBackend()
    val router = InputRouter(backend, VtInputParser(), 25L, null, 0, 0, backend::nowNanos)
    assertFailsWith<IllegalArgumentException> { router.poll(-1L) }
    assertFailsWith<IllegalArgumentException> { router.poll(-100L) }

    router.close()
    assertFailsWith<IllegalStateException> { router.poll(0L) }
    assertFailsWith<IllegalStateException> { router.poll(10L) }
    assertThat(backend.isClosed).isFalse()
  }

  @Test
  fun poll_loneEscapeExpiresAfterTimeout_emitsEscapeKey() {
    val backend = FakeClockBackend()
    backend.enqueue(0x1B)
    InputRouter(backend, VtInputParser(), 25L, null, 0, 0, backend::nowNanos).use { router ->
      val events = router.poll(100L)
      assertThat(events).containsExactly(keyEvent(KeyCode.Escape))
      assertThat(backend.recordedReadTimeouts).containsExactly(100L, 25L).inOrder()
      assertThat(backend.nowNanos).isEqualTo(25_000_000L)
    }
  }

  @Test
  fun poll_escapeSequenceBeforeTimeout_emitsArrowWithoutSpuriousEscape() {
    val backend = FakeClockBackend()
    backend.enqueueStep { 0x1B }
    backend.enqueueStep {
      backend.advanceMs(5L)
      '['.code
    }
    backend.enqueueStep {
      backend.advanceMs(1L)
      'A'.code
    }

    InputRouter(backend, VtInputParser(), 25L, null, 0, 0, backend::nowNanos).use { router ->
      assertThat(router.poll(100L)).containsExactly(keyEvent(KeyCode.Up))
      // Negative control: timer was cleared; advancing past timeout emits no spurious Escape.
      backend.advanceMs(50L)
      assertThat(router.poll(0L)).isEmpty()
    }
  }

  @Test
  fun poll_escapeAcrossShortPolls_preservesTimerAndFlushesOnLaterPoll() {
    val backend = FakeClockBackend()
    backend.enqueue(0x1B)
    InputRouter(backend, VtInputParser(), 25L, null, 0, 0, backend::nowNanos).use { router ->
      assertThat(router.poll(10L)).isEmpty()
      assertThat(backend.nowNanos).isEqualTo(10_000_000L)

      assertThat(router.poll(10L)).isEmpty()
      assertThat(backend.nowNanos).isEqualTo(20_000_000L)

      assertThat(router.poll(20L)).containsExactly(keyEvent(KeyCode.Escape))
      assertThat(backend.recordedReadTimeouts).containsExactly(10L, 10L, 10L, 5L).inOrder()
      assertThat(backend.nowNanos).isEqualTo(25_000_000L)
    }
  }

  @Test
  fun poll_escapeAcrossNanoTimeWraparound_expiresAfterExactDuration() {
    val startNearMax = Long.MAX_VALUE - 5_000_000L
    val backend = FakeClockBackend(initialNanos = startNearMax)
    backend.enqueue(0x1B)
    InputRouter(backend, VtInputParser(), 25L, null, 0, 0, backend::nowNanos).use { router ->
      // 20ms crosses Long.MAX_VALUE -> Long.MIN_VALUE; must NOT prematurely expire.
      assertThat(router.poll(20L)).isEmpty()
      assertThat(backend.nowNanos).isLessThan(0L)

      // Remaining 5ms flushes Escape cleanly.
      assertThat(router.poll(10L)).containsExactly(keyEvent(KeyCode.Escape))
      assertThat(backend.recordedReadTimeouts).containsExactly(20L, 20L, 5L).inOrder()
    }
  }

  @Test
  fun poll_doubleEscape_emitsFirstImmediatelyAndResetsTimerForSecond() {
    val backend = FakeClockBackend()
    backend.enqueueStep { 0x1B }
    backend.enqueueStep {
      backend.advanceMs(10L)
      0x1B
    }
    InputRouter(backend, VtInputParser(), 25L, null, 0, 0, backend::nowNanos).use { router ->
      assertThat(router.poll(100L)).containsExactly(keyEvent(KeyCode.Escape))
      assertThat(backend.nowNanos).isEqualTo(10_000_000L)

      // 15ms later (25ms from first ESC, 15ms from second ESC): second ESC must NOT expire yet.
      assertThat(router.poll(15L)).isEmpty()
      assertThat(backend.nowNanos).isEqualTo(25_000_000L)

      // 10ms later (25ms from second ESC): second ESC expires.
      assertThat(router.poll(20L)).containsExactly(keyEvent(KeyCode.Escape))
      assertThat(backend.nowNanos).isEqualTo(35_000_000L)
    }
  }

  @Test
  fun poll_frozenClockOnReadTimeout_returnsImmediatelyWithoutBusySpin() {
    val backend = FakeClockBackend(advanceClockOnTimeout = false)
    InputRouter(backend, VtInputParser(), 25L, null, 0, 0, backend::nowNanos).use { router ->
      assertThat(router.poll(50L)).isEmpty()
      assertThat(backend.recordedReadTimeouts).containsExactly(50L)
    }
  }

  @Test
  fun poll_repeatedSubMilliReadTimeout_boundsRetriesAndStillEmitsExpiredEscape() {
    // Sub-ms (+1ns) timeouts from start of poll(50L) terminate in 3 bounded reads.
    val startBackend = FakeClockBackend(timeoutAdvanceNanos = 1L)
    InputRouter(startBackend, VtInputParser(), 25L, null, 0, 0, startBackend::nowNanos).use { router
      ->
      assertThat(router.poll(50L)).isEmpty()
      assertThat(startBackend.recordedReadTimeouts).containsExactly(50L, 50L, 50L).inOrder()
      assertThat(startBackend.nowNanos).isEqualTo(3L)
    }

    // After a 24.5ms early wakeup on readByte(25L), repeated +1ns timeouts on readByte(1L)
    // terminate in 3 bounded reads rather than spinning 500,000 times.
    val afterEarlyWakeBackend = FakeClockBackend(timeoutAdvanceNanos = 1L)
    afterEarlyWakeBackend.enqueueStep { 0x1B }
    afterEarlyWakeBackend.enqueueStep {
      afterEarlyWakeBackend.advanceNanos(24_500_000L)
      TerminalBackend.READ_TIMEOUT
    }
    InputRouter(
        afterEarlyWakeBackend,
        VtInputParser(),
        25L,
        null,
        0,
        0,
        afterEarlyWakeBackend::nowNanos,
      )
      .use { router ->
        assertThat(router.poll(100L)).isEmpty()
        assertThat(afterEarlyWakeBackend.recordedReadTimeouts)
          .containsExactly(100L, 25L, 1L, 1L, 1L)
          .inOrder()
        assertThat(afterEarlyWakeBackend.nowNanos).isEqualTo(24_500_003L)
      }

    // Positive control: byte read and >=1ms wakeup reset sub-ms counter, and a sub-ms wakeup that
    // expires the escape timer still emits Escape unconditionally.
    val expiringBackend = FakeClockBackend(timeoutAdvanceNanos = 1L)
    expiringBackend.enqueueStep {
      expiringBackend.advanceNanos(1L)
      TerminalBackend.READ_TIMEOUT
    }
    expiringBackend.enqueueStep {
      expiringBackend.advanceNanos(1L)
      TerminalBackend.READ_TIMEOUT
    }
    expiringBackend.enqueueStep { 0x1B }
    expiringBackend.enqueueStep {
      expiringBackend.advanceNanos(24_500_000L)
      TerminalBackend.READ_TIMEOUT
    }
    expiringBackend.enqueueStep {
      expiringBackend.advanceNanos(1L)
      TerminalBackend.READ_TIMEOUT
    }
    expiringBackend.enqueueStep {
      expiringBackend.advanceNanos(1L)
      TerminalBackend.READ_TIMEOUT
    }
    expiringBackend.enqueueStep {
      expiringBackend.advanceNanos(500_000L)
      TerminalBackend.READ_TIMEOUT
    }
    InputRouter(expiringBackend, VtInputParser(), 25L, null, 0, 0, expiringBackend::nowNanos).use {
      router ->
      assertThat(router.poll(100L)).containsExactly(keyEvent(KeyCode.Escape))
      assertThat(expiringBackend.recordedReadTimeouts)
        .containsExactly(100L, 100L, 100L, 25L, 1L, 1L, 1L)
        .inOrder()
    }
  }

  @Test
  fun poll_realNanoTimeImmediateReadTimeout_returnsPromptlyWithoutBusySpin() {
    val backend = FakeClockBackend(advanceClockOnTimeout = false)
    InputRouter(backend).use { router ->
      assertThat(router.poll(Long.MAX_VALUE)).isEmpty()
      assertThat(backend.recordedReadTimeouts.size).isIn(1..10)
      assertThat(backend.recordedReadTimeouts.first()).isGreaterThan(0L)
    }
  }

  @Test
  fun poll_zeroTimeout_drainsSignalsAndExpiredEscapeWithoutReadingBackend() {
    val backend = FakeClockBackend()
    val parser = VtInputParser()
    InputRouter(backend, parser, 25L, null, 0, 0, backend::nowNanos).use { router ->
      assertThat(router.poll(0L)).isEmpty()
      assertThat(backend.recordedReadTimeouts).isEmpty()

      // Seed a pending ESC; negative control: poll(0L) before expiry returns empty without reading.
      backend.enqueue(0x1B)
      assertThat(router.poll(5L)).isEmpty()
      val readCountBeforeZeroPoll = backend.recordedReadTimeouts.size
      assertThat(router.poll(0L)).isEmpty()
      assertThat(backend.recordedReadTimeouts).hasSize(readCountBeforeZeroPoll)

      // Advance past timeout and send SIGINT; poll(0L) drains both without reading backend.
      backend.advanceMs(25L)
      backend.emitSignal(TerminalSignal.INT)

      assertThat(router.poll(0L))
        .containsExactly(TerminalEvent.Interrupt, keyEvent(KeyCode.Escape))
        .inOrder()
      assertThat(backend.recordedReadTimeouts).hasSize(readCountBeforeZeroPoll)
    }
  }

  @Test
  fun poll_earlyReadTimeoutWakeup_finishesEscapeWaitAndEmitsEscape() {
    val backend = FakeClockBackend()
    backend.enqueueStep { 0x1B }
    backend.enqueueStep {
      backend.advanceNanos(24_500_000L)
      TerminalBackend.READ_TIMEOUT
    }
    InputRouter(backend, VtInputParser(), 25L, null, 0, 0, backend::nowNanos).use { router ->
      val events = router.poll(100L)
      assertThat(events).containsExactly(keyEvent(KeyCode.Escape))
      assertThat(backend.recordedReadTimeouts).containsExactly(100L, 25L, 1L).inOrder()
      assertThat(backend.nowNanos).isEqualTo(25_500_000L)
    }

    // Negative control: when poll budget itself is shorter than escapeTimeoutMs, finishes the
    // remaining poll budget cleanly without flushing ESC early.
    val shortBudgetBackend = FakeClockBackend()
    shortBudgetBackend.enqueueStep { 0x1B }
    shortBudgetBackend.enqueueStep {
      shortBudgetBackend.advanceNanos(20_000_000L)
      TerminalBackend.READ_TIMEOUT
    }
    InputRouter(
        shortBudgetBackend,
        VtInputParser(),
        25L,
        null,
        0,
        0,
        shortBudgetBackend::nowNanos,
      )
      .use { router ->
        assertThat(router.poll(24L)).isEmpty()
        assertThat(shortBudgetBackend.recordedReadTimeouts).containsExactly(24L, 24L, 4L).inOrder()
        assertThat(shortBudgetBackend.nowNanos).isEqualTo(24_000_000L)
      }
  }

  @Test
  fun poll_signalAndExpiredEscapeOnReadTimeout_emitsBothEvents() {
    val intBackend = FakeClockBackend()
    intBackend.enqueueStep { 0x1B }
    intBackend.enqueueStep {
      intBackend.advanceMs(25L)
      intBackend.emitSignal(TerminalSignal.INT)
      TerminalBackend.READ_TIMEOUT
    }
    InputRouter(intBackend, VtInputParser(), 25L, null, 0, 0, intBackend::nowNanos).use { router ->
      assertThat(router.poll(100L))
        .containsExactly(TerminalEvent.Interrupt, keyEvent(KeyCode.Escape))
        .inOrder()
    }

    val winchBackend = FakeClockBackend(initialSize = TerminalSize(80, 24))
    winchBackend.enqueueStep { 0x1B }
    winchBackend.enqueueStep {
      winchBackend.advanceMs(25L)
      winchBackend.currentSize = TerminalSize(100, 35)
      winchBackend.emitSignal(TerminalSignal.WINCH)
      TerminalBackend.READ_TIMEOUT
    }
    InputRouter(winchBackend, VtInputParser(), 25L, null, 0, 0, winchBackend::nowNanos).use { router
      ->
      assertThat(router.poll(100L))
        .containsExactly(TerminalEvent.Resize(TerminalSize(100, 35)), keyEvent(KeyCode.Escape))
        .inOrder()
    }
  }

  @Test
  fun poll_preExistingPendingEscapeAndExternalReset_syncsEscapeTimer() {
    val backend = FakeClockBackend()
    val parser = VtInputParser()
    assertThat(parser.feed(byteArrayOf(0x1B))).isEmpty()

    InputRouter(backend, parser, 25L, null, 0, 0, backend::nowNanos).use { router ->
      assertThat(router.poll(10L)).isEmpty()
      assertThat(router.poll(20L)).containsExactly(keyEvent(KeyCode.Escape))
      assertThat(backend.nowNanos).isEqualTo(25_000_000L)

      // External parser.reset() clears stale timer without emitting a spurious Escape.
      backend.enqueue(0x1B)
      assertThat(router.poll(5L)).isEmpty()
      parser.reset()
      backend.advanceMs(50L)
      assertThat(router.poll(0L)).isEmpty()
    }
  }

  @Test
  fun poll_longMaxTimeout_clampsWaitSafelyWithoutOverflow() {
    val backend = FakeClockBackend()
    backend.enqueue('z'.code)
    InputRouter(backend, VtInputParser(), 25L, null, 0, 0, backend::nowNanos).use { router ->
      assertThat(router.poll(Long.MAX_VALUE)).containsExactly(keyEvent(KeyCode.Char('z'.code)))
      assertThat(backend.recordedReadTimeouts).hasSize(1)
      assertThat(backend.recordedReadTimeouts.single()).isGreaterThan(0L)
    }
  }

  @Test
  fun poll_eofWithPendingEscapePasteOrCleanStream_flushesPendingBeforeEof() {
    val pendingEscBackend = FakeClockBackend()
    pendingEscBackend.enqueue(0x1B, TerminalBackend.READ_EOF)
    InputRouter(
        pendingEscBackend,
        VtInputParser(),
        25L,
        null,
        0,
        0,
        pendingEscBackend::nowNanos,
      )
      .use { router ->
        assertThat(router.poll(100L))
          .containsExactly(keyEvent(KeyCode.Escape), TerminalEvent.Eof)
          .inOrder()
      }

    val pendingPasteBackend = FakeClockBackend()
    for (b in "\u001B[200~partial".toByteArray(Charsets.UTF_8)) {
      pendingPasteBackend.enqueue(b.toInt() and 0xFF)
    }
    pendingPasteBackend.enqueue(TerminalBackend.READ_EOF)
    InputRouter(
        pendingPasteBackend,
        VtInputParser(),
        25L,
        null,
        0,
        0,
        pendingPasteBackend::nowNanos,
      )
      .use { router ->
        assertThat(router.poll(100L))
          .containsExactly(TerminalEvent.Paste("partial"), TerminalEvent.Eof)
          .inOrder()
      }

    val cleanEofBackend = FakeClockBackend()
    cleanEofBackend.enqueue(TerminalBackend.READ_EOF)
    InputRouter(cleanEofBackend, VtInputParser(), 25L, null, 0, 0, cleanEofBackend::nowNanos).use {
      router ->
      assertThat(router.poll(100L)).containsExactly(TerminalEvent.Eof)
    }
  }

  @Test
  fun poll_eofWithConcurrentSignals_drainsSignalsBeforePendingEscapeAndEof() {
    val openBackend = FakeClockBackend(initialSize = TerminalSize(80, 24))
    openBackend.enqueueStep { 0x1B }
    openBackend.enqueueStep {
      openBackend.currentSize = TerminalSize(110, 42)
      openBackend.emitSignal(TerminalSignal.WINCH)
      openBackend.emitSignal(TerminalSignal.INT)
      TerminalBackend.READ_EOF
    }
    InputRouter(openBackend, VtInputParser(), 25L, null, 0, 0, openBackend::nowNanos).use { router
      ->
      assertThat(router.poll(100L))
        .containsExactly(
          TerminalEvent.Interrupt,
          TerminalEvent.Resize(TerminalSize(110, 42)),
          keyEvent(KeyCode.Escape),
          TerminalEvent.Eof,
        )
        .inOrder()
    }

    // Negative control: when backend closes before returning READ_EOF, stale WINCH is dropped
    // cleanly while SIGINT is still emitted before Eof.
    val closedBackend = FakeClockBackend(initialSize = TerminalSize(80, 24))
    closedBackend.enqueueStep {
      closedBackend.emitSignal(TerminalSignal.INT)
      closedBackend.emitSignal(TerminalSignal.WINCH)
      closedBackend.close()
      TerminalBackend.READ_EOF
    }
    InputRouter(closedBackend, VtInputParser(), 25L, null, 0, 0, closedBackend::nowNanos).use {
      router ->
      assertThat(router.poll(100L))
        .containsExactly(TerminalEvent.Interrupt, TerminalEvent.Eof)
        .inOrder()
    }
  }

  @Test
  fun poll_interruptAndCoalescedWinch_readsSizeOnPollThreadNotSignalThread() {
    val backend = FakeClockBackend(initialSize = TerminalSize(80, 24))
    val sizeThread = AtomicReference<Thread?>()
    val sizeCalls = AtomicInteger(0)
    backend.onSizeCalled = {
      sizeCalls.incrementAndGet()
      sizeThread.set(Thread.currentThread())
    }

    InputRouter(backend, VtInputParser(), 25L, null, 0, 0, backend::nowNanos).use { router ->
      val signalThread =
        Thread(
          {
            backend.currentSize = TerminalSize(90, 30)
            backend.emitSignal(TerminalSignal.WINCH)
            backend.currentSize = TerminalSize(120, 40)
            backend.emitSignal(TerminalSignal.WINCH)
            backend.emitSignal(TerminalSignal.WINCH)
            backend.emitSignal(TerminalSignal.INT)
          },
          "test-signal-thread",
        )
      signalThread.start()
      signalThread.join()

      // Signal thread must never invoke backend.size().
      assertThat(sizeCalls.get()).isEqualTo(0)

      val events = router.poll(0L)
      assertThat(events)
        .containsExactly(TerminalEvent.Interrupt, TerminalEvent.Resize(TerminalSize(120, 40)))
        .inOrder()
      assertThat(sizeCalls.get()).isEqualTo(1)
      assertThat(sizeThread.get()).isSameInstanceAs(Thread.currentThread())
    }
  }

  @Test
  fun poll_winchOnClosedOrConcurrentlyClosedBackend_dropsStaleResizeCleanly() {
    val closedBackend = FakeClockBackend()
    InputRouter(closedBackend, VtInputParser(), 25L, null, 0, 0, closedBackend::nowNanos).use {
      router ->
      closedBackend.emitSignal(TerminalSignal.WINCH)
      closedBackend.close()
      assertThat(router.poll(0L)).isEmpty()
    }

    // Concurrent close between isClosed check and size() call: IllegalStateException is dropped.
    val racingBackend = FakeClockBackend()
    racingBackend.onSizeCalled = {
      racingBackend.close()
      error("closed concurrently")
    }
    InputRouter(racingBackend, VtInputParser(), 25L, null, 0, 0, racingBackend::nowNanos).use {
      router ->
      racingBackend.emitSignal(TerminalSignal.WINCH)
      assertThat(router.poll(0L)).isEmpty()
    }

    // Negative control: IllegalStateException on an OPEN backend is NOT swallowed.
    val brokenOpenBackend = FakeClockBackend()
    brokenOpenBackend.onSizeCalled = { error("unexpected driver failure") }
    InputRouter(
        brokenOpenBackend,
        VtInputParser(),
        25L,
        null,
        0,
        0,
        brokenOpenBackend::nowNanos,
      )
      .use { router ->
        brokenOpenBackend.emitSignal(TerminalSignal.WINCH)
        val err = assertFailsWith<IllegalStateException> { router.poll(0L) }
        assertThat(err).hasMessageThat().contains("unexpected driver failure")
      }
  }

  @Test
  fun poll_winchConcurrentCloseIoErrors_dropsWhenClosedAndPropagatesWhenOpen() {
    val factories: List<() -> Throwable> =
      listOf(
        { IOError(IOException("pty closed")) },
        { IOException("ebadf") },
        { UncheckedIOException(IOException("closed stream")) },
      )

    for (factory in factories) {
      // Concurrent close: backend becomes closed before throwing -> resize is dropped cleanly.
      val racingBackend = FakeClockBackend()
      racingBackend.onSizeCalled = {
        racingBackend.close()
        throw factory()
      }
      InputRouter(racingBackend, VtInputParser(), 25L, null, 0, 0, racingBackend::nowNanos).use {
        router ->
        racingBackend.emitSignal(TerminalSignal.WINCH)
        assertThat(router.poll(0L)).isEmpty()
      }

      // Negative control: same exception while backend is still OPEN MUST propagate.
      val openBackend = FakeClockBackend()
      val expected = factory()
      openBackend.onSizeCalled = { throw expected }
      InputRouter(openBackend, VtInputParser(), 25L, null, 0, 0, openBackend::nowNanos).use { router
        ->
        openBackend.emitSignal(TerminalSignal.WINCH)
        val thrown = assertFailsWith<Throwable> { router.poll(0L) }
        assertThat(thrown).isSameInstanceAs(expected)
      }
    }
  }

  @Test
  fun constructor_winchRegistrationFails_rollsBackIntHandleAndPreservesSuppressed() {
    val intClosed = AtomicInteger(0)
    val backend = FakeClockBackend()
    backend.onSignalInterceptor = { signal, defaultRegister ->
      when (signal) {
        TerminalSignal.INT -> {
          val handle = defaultRegister()
          AutoCloseable {
            intClosed.incrementAndGet()
            handle.close()
          }
        }
        TerminalSignal.WINCH -> error("winch registration failed")
      }
    }

    val err = assertFailsWith<IllegalStateException> { InputRouter(backend) }
    assertThat(err).hasMessageThat().contains("winch registration failed")
    assertThat(intClosed.get()).isEqualTo(1)
    assertThat(backend.activeSignalCount(TerminalSignal.INT)).isEqualTo(0)

    // Rollback close failure is attached as suppressed rather than masking primary error.
    val suppressedBackend = FakeClockBackend()
    suppressedBackend.onSignalInterceptor = { signal, _ ->
      when (signal) {
        TerminalSignal.INT -> AutoCloseable { error("int close failed") }
        TerminalSignal.WINCH -> error("winch primary failure")
      }
    }
    val primary = assertFailsWith<IllegalStateException> { InputRouter(suppressedBackend) }
    assertThat(primary).hasMessageThat().contains("winch primary failure")
    assertThat(primary.suppressed).hasLength(1)
    assertThat(primary.suppressed[0]).hasMessageThat().contains("int close failed")
  }

  @Test
  fun close_calledTwice_unregistersSignalsIdempotentlyWithoutClosingBackend() {
    val backend = FakeClockBackend()
    val router = InputRouter(backend)
    assertThat(backend.activeSignalCount(TerminalSignal.INT)).isEqualTo(1)
    assertThat(backend.activeSignalCount(TerminalSignal.WINCH)).isEqualTo(1)

    router.close()
    router.close()

    assertThat(backend.activeSignalCount(TerminalSignal.INT)).isEqualTo(0)
    assertThat(backend.activeSignalCount(TerminalSignal.WINCH)).isEqualTo(0)
    assertThat(backend.isClosed).isFalse()
  }

  @Test
  fun poll_testTerminalBackendInputAndSignals_routesEscapeMouseAndResize() {
    TestTerminalBackend(initialSize = TerminalSize(80, 24)).use { backend ->
      InputRouter(backend).use { router ->
        backend.pushInput("\u001B[A")
        assertThat(router.poll(50L)).containsExactly(keyEvent(KeyCode.Up))

        backend.pushInput("\u001B[<0;5;3M")
        assertThat(router.poll(50L))
          .containsExactly(
            TerminalEvent.Input(
              TerminalInputEvent.Pointer(PointerKind.DOWN, col = 4, row = 2, MouseButton.LEFT),
            ),
          )

        backend.resize(100, 30, emitSignal = true)
        assertThat(router.poll(0L)).containsExactly(TerminalEvent.Resize(TerminalSize(100, 30)))

        backend.pushInput(byteArrayOf(0x03))
        val ctrlCEvent = router.poll(50L).single() as TerminalEvent.Input
        assertThat(InputRouter.isInterruptKey(ctrlCEvent.event as TerminalInputEvent.Key)).isTrue()

        backend.pushEof()
        assertThat(router.poll(50L)).containsExactly(TerminalEvent.Eof)
      }
    }
  }
}

class InputRouterDispatchTest {
  @Test
  fun mapPointer_subViewportBounds_translatesInBoundsAndDropsOutOfBoundsDownAndScroll() {
    val backend = FakeClockBackend()
    InputRouter(
        backend,
        viewportSize = TerminalSize(10, 5),
        originCol = 4,
        originRow = 2,
      )
      .use { router ->
        // Exact in-bounds corners: (0, 0) and (9, 4).
        val topLeft = TerminalInputEvent.Pointer(PointerKind.DOWN, col = 4, row = 2)
        val bottomRight =
          TerminalInputEvent.Pointer(
            PointerKind.SCROLL,
            col = 13,
            row = 6,
            button = MouseButton.NONE,
            scrollDeltaY = 1,
          )
        assertThat(router.mapPointer(topLeft)).isEqualTo(topLeft.copy(col = 0, row = 0))
        assertThat(router.mapPointer(bottomRight)).isEqualTo(bottomRight.copy(col = 9, row = 4))

        // Out-of-bounds negative controls: -1 and size on both axes drop DOWN and SCROLL.
        val outOfBoundsCoords = listOf(3 to 2, 14 to 2, 4 to 1, 4 to 7)
        for ((col, row) in outOfBoundsCoords) {
          assertThat(router.mapPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col, row)))
            .isNull()
          assertThat(
              router.mapPointer(
                TerminalInputEvent.Pointer(
                  PointerKind.SCROLL,
                  col,
                  row,
                  button = MouseButton.NONE,
                  scrollDeltaY = -1,
                ),
              ),
            )
            .isNull()
        }

        // MOVE, UP, CANCEL outside bounds are forwarded unclamped so active drags finish cleanly.
        for (kind in listOf(PointerKind.MOVE, PointerKind.UP, PointerKind.CANCEL)) {
          val ev = TerminalInputEvent.Pointer(kind, col = 1, row = 9)
          assertThat(router.mapPointer(ev)).isEqualTo(ev.copy(col = -3, row = 7))
        }

        // Clearing viewportSize forwards all translated coordinates without dropping.
        router.setViewportBounds(size = null, originCol = 4, originRow = 2)
        val outsideDown = TerminalInputEvent.Pointer(PointerKind.DOWN, col = 0, row = 0)
        assertThat(router.mapPointer(outsideDown)).isEqualTo(outsideDown.copy(col = -4, row = -2))
      }
  }

  @Test
  fun constructorAndSetViewportBounds_negativeOrigin_throwsWithoutLeakingOrMutating() {
    val backend = FakeClockBackend()
    assertFailsWith<IllegalArgumentException> {
      InputRouter(backend, originCol = -1, originRow = 0)
    }
    assertFailsWith<IllegalArgumentException> {
      InputRouter(backend, originCol = 0, originRow = -1)
    }
    assertFailsWith<IllegalArgumentException> {
      InputRouter(backend, originCol = -3, originRow = -2)
    }
    // Validation must fail before registering any signal handlers.
    assertThat(backend.activeSignalCount(TerminalSignal.INT)).isEqualTo(0)
    assertThat(backend.activeSignalCount(TerminalSignal.WINCH)).isEqualTo(0)

    InputRouter(
        backend,
        viewportSize = TerminalSize(10, 5),
        originCol = 4,
        originRow = 2,
      )
      .use { router ->
        assertFailsWith<IllegalArgumentException> {
          router.setViewportBounds(TerminalSize(20, 10), originCol = -1, originRow = 0)
        }
        assertFailsWith<IllegalArgumentException> {
          router.setViewportBounds(TerminalSize(20, 10), originCol = 3, originRow = -1)
        }
        // Prior bounds (10x5 at origin 4,2) MUST remain intact after rejected mutations.
        val topLeft = TerminalInputEvent.Pointer(PointerKind.DOWN, col = 4, row = 2)
        assertThat(router.mapPointer(topLeft)).isEqualTo(topLeft.copy(col = 0, row = 0))
        assertThat(
            router.mapPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 14, row = 2)),
          )
          .isNull()
      }
  }

  @Test
  fun mapPointerAndDispatch_pixelCoordsWithOrigins_clearsAtNonZeroAndPreservesAtZero() {
    val actions = mutableListOf<HostActionEvent>()
    val player =
      TerminalDocumentPlayer(
        profile = StandardTerminalProfile(),
        onHostAction = { actions.add(it) },
      )
    player.setViewport(TerminalMetrics(columns = 20, rows = 8))
    player.load(encodeButtonOnlyDocument(actionId = 505))
    player.renderFrame()

    val backend = FakeClockBackend()
    InputRouter(
        backend,
        viewportSize = TerminalSize(20, 8),
        originCol = 10,
        originRow = 5,
      )
      .use { router ->
        val globalDown =
          TerminalInputEvent.Pointer(
            PointerKind.DOWN,
            col = 12,
            row = 6,
            pixelX = 100f,
            pixelY = 104f,
          )
        val globalUp = globalDown.copy(kind = PointerKind.UP)

        assertThat(router.mapPointer(globalDown))
          .isEqualTo(globalDown.copy(col = 2, row = 1, pixelX = null, pixelY = null))

        // Dispatching with global pixel coords hits the translated local button (not local
        // 100,104).
        router.dispatch(globalDown, player)
        assertThat(router.dispatch(globalUp, player)).isTrue()
        assertThat(actions).containsExactly(HostActionEvent.IdAction(505, ""))

        // Outside-viewport UP carrying global pixel coords inside local button MUST NOT spoof a
        // tap.
        actions.clear()
        router.dispatch(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 10, row = 5), player)
        val spoofedUp =
          TerminalInputEvent.Pointer(
            PointerKind.UP,
            col = 0,
            row = 0,
            pixelX = 4f,
            pixelY = 8f,
          )
        assertThat(router.mapPointer(spoofedUp))
          .isEqualTo(spoofedUp.copy(col = -10, row = -5, pixelX = null, pixelY = null))
        router.dispatch(spoofedUp, player)
        assertThat(actions).isEmpty()

        // Negative control: at (0, 0) origin, sub-cell pixelX/pixelY are preserved verbatim.
        router.setViewportBounds(TerminalSize(20, 8), originCol = 0, originRow = 0)
        val zeroOriginDown =
          TerminalInputEvent.Pointer(
            PointerKind.DOWN,
            col = 2,
            row = 1,
            pixelX = 19.5f,
            pixelY = 23.25f,
          )
        assertThat(router.mapPointer(zeroOriginDown)).isSameInstanceAs(zeroOriginDown)
      }
  }

  @Test
  fun mapPointer_extremeIntCoordinates_preventsOverflowAndSaturates() {
    val backend = FakeClockBackend()
    val hugeOriginCol = Int.MAX_VALUE - 4
    val hugeOriginRow = Int.MAX_VALUE - 2
    InputRouter(
        backend,
        viewportSize = TerminalSize(10, 5),
        originCol = hugeOriginCol,
        originRow = hugeOriginRow,
      )
      .use { router ->
        // Int.MIN_VALUE - (Int.MAX_VALUE - 4) would wrap to +5 in 32-bit Int; must drop as OOB!
        assertThat(
            router.mapPointer(
              TerminalInputEvent.Pointer(
                PointerKind.DOWN,
                col = Int.MIN_VALUE,
                row = hugeOriginRow,
              ),
            ),
          )
          .isNull()
        assertThat(
            router.mapPointer(
              TerminalInputEvent.Pointer(
                PointerKind.SCROLL,
                col = hugeOriginCol,
                row = Int.MIN_VALUE,
                button = MouseButton.NONE,
                scrollDeltaY = 1,
              ),
            ),
          )
          .isNull()

        // MOVE and UP saturate to Int.MIN_VALUE instead of wrapping to positive in-bounds coords.
        for (kind in listOf(PointerKind.MOVE, PointerKind.UP)) {
          val ev =
            TerminalInputEvent.Pointer(
              kind,
              col = Int.MIN_VALUE,
              row = Int.MIN_VALUE,
              pixelX = 12f,
              pixelY = 16f,
            )
          assertThat(router.mapPointer(ev))
            .isEqualTo(
              ev.copy(col = Int.MIN_VALUE, row = Int.MIN_VALUE, pixelX = null, pixelY = null),
            )
        }

        // Positive control: Int.MAX_VALUE lands cleanly in bounds at local (4, 2).
        val maxInBounds =
          TerminalInputEvent.Pointer(PointerKind.DOWN, col = Int.MAX_VALUE, row = Int.MAX_VALUE)
        assertThat(router.mapPointer(maxInBounds))
          .isEqualTo(maxInBounds.copy(col = 4, row = 2, pixelX = null, pixelY = null))
      }
  }

  @Test
  fun dispatch_dragOutsideViewport_cancelsTapWithoutWedgingSubsequentClick() {
    val actions = mutableListOf<HostActionEvent>()
    val player =
      TerminalDocumentPlayer(
        profile = StandardTerminalProfile(),
        onHostAction = { actions.add(it) },
      )
    player.setViewport(TerminalMetrics(columns = 20, rows = 8))
    player.load(encodeButtonOnlyDocument(actionId = 606))
    player.renderFrame()

    InputRouter(
        FakeClockBackend(),
        viewportSize = TerminalSize(20, 8),
        originCol = 10,
        originRow = 5,
      )
      .use { router ->
        // Press inside button at local (2, 1), drag & release outside viewport at local (-8, -4).
        router.dispatch(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 12, row = 6), player)
        router.dispatch(TerminalInputEvent.Pointer(PointerKind.MOVE, col = 2, row = 1), player)
        router.dispatch(TerminalInputEvent.Pointer(PointerKind.UP, col = 2, row = 1), player)
        assertThat(actions).isEmpty()

        // Subsequent in-bounds click MUST succeed (gesture tracker not wedged).
        router.dispatch(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 12, row = 6), player)
        assertThat(
            router.dispatch(TerminalInputEvent.Pointer(PointerKind.UP, col = 12, row = 6), player),
          )
          .isTrue()
        assertThat(actions).containsExactly(HostActionEvent.IdAction(606, ""))
      }
  }

  @Test
  fun dispatch_subViewportPointerAndKey_clicksOnlyInBoundsAndRoutesKeys() {
    val actions = mutableListOf<HostActionEvent>()
    val player =
      TerminalDocumentPlayer(
        profile = StandardTerminalProfile(),
        onHostAction = { actions.add(it) },
      )
    player.setViewport(TerminalMetrics(columns = 20, rows = 8))
    player.load(encodeButtonOnlyDocument(actionId = 101))
    player.renderFrame()

    val backend = FakeClockBackend()
    InputRouter(
        backend,
        viewportSize = TerminalSize(20, 8),
        originCol = 10,
        originRow = 5,
      )
      .use { router ->
        // Negative control: out-of-bounds DOWN is dropped and fires zero actions.
        assertThat(
            router.dispatch(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 9, row = 5), player),
          )
          .isFalse()
        assertThat(actions).isEmpty()

        // Positive control: translated in-bounds click hits button at local (2, 1) -> global (12,
        // 6).
        router.dispatch(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 12, row = 6), player)
        assertThat(
            router.dispatch(TerminalInputEvent.Pointer(PointerKind.UP, col = 12, row = 6), player),
          )
          .isTrue()
        assertThat(actions).containsExactly(HostActionEvent.IdAction(101, ""))

        // Key dispatch routes Tab + Enter to focus and activate the button.
        actions.clear()
        assertThat(router.dispatch(TerminalInputEvent.Key(KeyCode.Tab), player)).isTrue()
        assertThat(router.dispatch(TerminalInputEvent.Key(KeyCode.Enter), player)).isTrue()
        assertThat(actions).containsExactly(HostActionEvent.IdAction(101, ""))
      }
  }

  @Test
  fun dispatchPaste_activeMultilineTextInput_normalizesNewlinesUnicodeAndStripsControls() {
    val player = TerminalDocumentPlayer(profile = StandardTerminalProfile())
    player.setViewport(TerminalMetrics(columns = 20, rows = 8))
    player.load(encodeTextInputAndButtonDocument(singleLine = false, actionId = 202))
    player.renderFrame()

    // Click TextInputLayout at cell (2, 1) to start active TextInputSession.
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 2, row = 1))
    assertThat(player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 2, row = 1)))
      .isTrue()

    InputRouter(FakeClockBackend()).use { router ->
      // Negative controls: empty paste and control/surrogate-only paste return false cleanly.
      assertThat(router.dispatchPaste(TerminalEvent.Paste(""), player)).isFalse()
      assertThat(
          router.dispatchPaste(
            TerminalEvent.Paste(
              "\u0000\u0003\u0007\u0009\u001B\u007F\u0080\u0085\u009F\uDFFF\uD800",
            ),
            player,
          ),
        )
        .isFalse()
      assertThat(player.snapshotState()[TEXT_DATA_ID]).isEqualTo("")

      val payload =
        "Hi \uD83D\uDE80\r\nline2\rline3\n" +
          "\u0000\u0003\u0007\t\u001B\u007F\u0080\u0085\u009F\uDFFF\uD800end"
      assertThat(router.dispatchPaste(TerminalEvent.Paste(payload), player)).isTrue()
      assertThat(player.snapshotState()[TEXT_DATA_ID])
        .isEqualTo("Hi \uD83D\uDE80\nline2\nline3\nend")
    }
  }

  @Test
  fun dispatchPaste_activeSingleLineTextInput_stopsAfterEnterWithoutActivatingFocusedButton() {
    val actions = mutableListOf<HostActionEvent>()
    val player =
      TerminalDocumentPlayer(
        profile = StandardTerminalProfile(),
        onHostAction = { actions.add(it) },
      )
    player.setViewport(TerminalMetrics(columns = 20, rows = 8))
    player.load(encodeTextInputAndButtonDocument(singleLine = true, actionId = 303))
    player.renderFrame()

    // Focus the clickable button first, then open the single-line TextInputSession.
    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Tab))).isTrue()
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 2, row = 1))
    assertThat(player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 2, row = 1)))
      .isTrue()

    InputRouter(FakeClockBackend()).use { router ->
      // CRLF commits single-line input; trailing " \n" MUST NOT click the focused button!
      assertThat(router.dispatchPaste(TerminalEvent.Paste("abc\r\n \n"), player)).isTrue()
      assertThat(player.snapshotState()[TEXT_DATA_ID]).isEqualTo("abc")
      assertThat(actions).isEmpty()

      // Verify button really is still focused (proving the guard prevented activation).
      assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char(' '.code)))).isTrue()
      assertThat(actions).containsExactly(HostActionEvent.IdAction(303, ""))

      // Bare CR commits single-line input identically without leaking trailing "b " to the button.
      val crActions = mutableListOf<HostActionEvent>()
      val crPlayer =
        TerminalDocumentPlayer(
          profile = StandardTerminalProfile(),
          onHostAction = { crActions.add(it) },
        )
      crPlayer.setViewport(TerminalMetrics(columns = 20, rows = 8))
      crPlayer.load(encodeTextInputAndButtonDocument(singleLine = true, actionId = 304))
      crPlayer.renderFrame()
      assertThat(crPlayer.dispatchKey(TerminalInputEvent.Key(KeyCode.Tab))).isTrue()
      crPlayer.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 2, row = 1))
      assertThat(
          crPlayer.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 2, row = 1)),
        )
        .isTrue()

      assertThat(router.dispatchPaste(TerminalEvent.Paste("a\rb "), crPlayer)).isTrue()
      assertThat(crPlayer.snapshotState()[TEXT_DATA_ID]).isEqualTo("a")
      assertThat(crActions).isEmpty()
      assertThat(crPlayer.dispatchKey(TerminalInputEvent.Key(KeyCode.Char(' '.code)))).isTrue()
      assertThat(crActions).containsExactly(HostActionEvent.IdAction(304, ""))
    }
  }

  @Test
  fun dispatchPaste_focusedButtonWithoutActiveTextInput_returnsFalseAndFiresZeroActions() {
    val actions = mutableListOf<HostActionEvent>()
    val player =
      TerminalDocumentPlayer(
        profile = StandardTerminalProfile(),
        onHostAction = { actions.add(it) },
      )
    player.setViewport(TerminalMetrics(columns = 20, rows = 8))
    player.load(encodeButtonOnlyDocument(actionId = 404))
    player.renderFrame()

    assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Tab))).isTrue()

    InputRouter(FakeClockBackend()).use { router ->
      assertThat(router.dispatchPaste(TerminalEvent.Paste(" \n\r\n"), player)).isFalse()
      assertThat(actions).isEmpty()

      // Positive control: direct Space key DOES activate the focused button.
      assertThat(player.dispatchKey(TerminalInputEvent.Key(KeyCode.Char(' '.code)))).isTrue()
      assertThat(actions).containsExactly(HostActionEvent.IdAction(404, ""))
    }
  }

  @Test
  fun isInterruptKey_ctrlCAndNegativeControls_matchesOnlyExactCtrlCPress() {
    val ctrl = KeyModifiers(ctrl = true)
    assertThat(InputRouter.isInterruptKey(TerminalInputEvent.Key(KeyCode.Char('c'.code), ctrl)))
      .isTrue()

    // Integration with VtInputParser: raw-mode 0x03 and Kitty CSI 99;5u both match.
    val parser = VtInputParser()
    val rawEvent = parser.feed(byteArrayOf(0x03)).single() as TerminalEvent.Input
    val kittyEvent =
      parser.feed("\u001B[99;5u".toByteArray(Charsets.UTF_8)).single() as TerminalEvent.Input
    assertThat(InputRouter.isInterruptKey(rawEvent.event as TerminalInputEvent.Key)).isTrue()
    assertThat(InputRouter.isInterruptKey(kittyEvent.event as TerminalInputEvent.Key)).isTrue()

    // Negative controls.
    val nonInterrupts =
      listOf(
        TerminalInputEvent.Key(KeyCode.Char('c'.code), KeyModifiers(ctrl = true, shift = true)),
        TerminalInputEvent.Key(KeyCode.Char('c'.code), KeyModifiers(ctrl = true, alt = true)),
        TerminalInputEvent.Key(KeyCode.Char('c'.code), KeyModifiers(ctrl = true, meta = true)),
        TerminalInputEvent.Key(KeyCode.Char('c'.code), ctrl, KeyEventType.RELEASE),
        TerminalInputEvent.Key(KeyCode.Char('c'.code), ctrl, KeyEventType.REPEAT),
        TerminalInputEvent.Key(KeyCode.Char('c'.code), KeyModifiers.NONE),
        TerminalInputEvent.Key(KeyCode.Char('c'.code), KeyModifiers(alt = true)),
        TerminalInputEvent.Key(KeyCode.Char('C'.code), ctrl),
        TerminalInputEvent.Key(KeyCode.Char('d'.code), ctrl),
      )
    for (key in nonInterrupts) {
      assertThat(InputRouter.isInterruptKey(key)).isFalse()
    }
  }
}

private const val TEXT_DATA_ID: Int = 42

private fun keyEvent(code: KeyCode, mods: KeyModifiers = KeyModifiers.NONE): TerminalEvent.Input =
  TerminalEvent.Input(TerminalInputEvent.Key(code, mods))

private fun encodeDocument(build: (WireBuffer) -> Unit): ByteArray {
  val wb = WireBuffer()
  build(wb)
  return wb.buffer.copyOf(wb.size())
}

private fun writeV8Header(wb: WireBuffer, width: Int, height: Int) {
  wb.start(Operations.HEADER)
  wb.writeInt(76283905)
  wb.writeInt(2)
  wb.writeInt(0)
  wb.writeInt(3)
  writeIntProperty(wb, Header.DOC_WIDTH, width)
  writeIntProperty(wb, Header.DOC_HEIGHT, height)
  writeIntProperty(
    wb,
    Header.DOC_PROFILES,
    RcProfiles.PROFILE_ANDROIDX or RcProfiles.PROFILE_EXPERIMENTAL,
  )
}

private fun writeIntProperty(wb: WireBuffer, key: Short, value: Int) {
  wb.writeShort(key.toInt())
  wb.writeShort(Int.SIZE_BYTES)
  wb.writeInt(value)
}

private fun encodeButtonOnlyDocument(actionId: Int): ByteArray = encodeDocument { wb ->
  writeV8Header(wb, width = 160, height = 128)
  RootLayoutComponent.apply(wb, 1)
  BoxLayout.apply(wb, 10, -1, 0, 0)
  WidthModifierOperation.apply(wb, 0, 80f)
  HeightModifierOperation.apply(wb, 0, 32f)
  PropertyBundleModifierOperation.apply(wb, 100, -1, intArrayOf(1, 34), intArrayOf(0, 1))
  ClickModifierOperation.apply(wb)
  HostActionOperation.apply(wb, actionId)
  ContainerEnd.apply(wb)
  ContainerEnd.apply(wb)
  ContainerEnd.apply(wb)
}

private fun encodeTextInputAndButtonDocument(singleLine: Boolean, actionId: Int): ByteArray =
  encodeDocument { wb ->
    writeV8Header(wb, width = 160, height = 128)
    TextData.apply(wb, TEXT_DATA_ID, "")
    RootLayoutComponent.apply(wb, 1)
    ColumnLayout.apply(wb, 2, -1, 0, 0, 0f)
    LayoutComponentContent.apply(wb, 3)

    val flags = if (singleLine) TextInputLayout.FLAG_SINGLE_LINE else 0
    TextInputLayout.apply(wb, 10, -1, TEXT_DATA_ID, 0, 0, flags, 0, 0, 0, 0)
    WidthModifierOperation.apply(wb, 0, 120f)
    HeightModifierOperation.apply(wb, 0, 32f)
    ContainerEnd.apply(wb)

    BoxLayout.apply(wb, 20, -1, 0, 0)
    WidthModifierOperation.apply(wb, 0, 80f)
    HeightModifierOperation.apply(wb, 0, 32f)
    PropertyBundleModifierOperation.apply(wb, 200, -1, intArrayOf(1, 34), intArrayOf(0, 1))
    ClickModifierOperation.apply(wb)
    HostActionOperation.apply(wb, actionId)
    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)

    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)
  }

private class FakeClockBackend(
  initialSize: TerminalSize = TerminalSize.DEFAULT,
  initialNanos: Long = 0L,
  private val advanceClockOnTimeout: Boolean = true,
  private val timeoutAdvanceNanos: Long? = null,
) : TerminalBackend {
  var currentSize: TerminalSize = initialSize
  var nowNanos: Long = initialNanos
  var onSizeCalled: (() -> Unit)? = null
  var onSignalInterceptor: ((TerminalSignal, () -> AutoCloseable) -> AutoCloseable)? = null

  val recordedReadTimeouts = mutableListOf<Long>()

  private val queue = ArrayDeque<() -> Int>()
  private val signals = SignalRegistry()
  private var closed = false

  override val isRawMode: Boolean = false
  override val isClosed: Boolean
    get() = closed

  fun advanceMs(ms: Long) {
    nowNanos += ms * 1_000_000L
  }

  fun advanceNanos(nanos: Long) {
    nowNanos += nanos
  }

  fun enqueue(vararg values: Int) {
    for (v in values) queue.addLast { v }
  }

  fun enqueueStep(step: () -> Int) {
    queue.addLast(step)
  }

  fun emitSignal(signal: TerminalSignal) {
    for (handler in signals.snapshot(signal)) handler()
  }

  fun activeSignalCount(signal: TerminalSignal): Int = signals.snapshot(signal).size

  override fun size(): TerminalSize {
    onSizeCalled?.invoke()
    check(!closed) { "Backend is closed" }
    return currentSize
  }

  override fun enterRawMode() = Unit

  override fun exitRawMode() = Unit

  override fun readByte(timeoutMs: Long): Int {
    require(timeoutMs >= 1L) { "timeoutMs must be >= 1, was $timeoutMs" }
    recordedReadTimeouts.add(timeoutMs)
    if (closed) return TerminalBackend.READ_EOF
    if (queue.isNotEmpty()) return queue.removeFirst().invoke()
    if (timeoutAdvanceNanos != null) {
      advanceNanos(timeoutAdvanceNanos)
    } else if (advanceClockOnTimeout) {
      advanceMs(timeoutMs)
    }
    return TerminalBackend.READ_TIMEOUT
  }

  override fun write(bytes: ByteArray) = Unit

  override fun flush() = Unit

  override fun onSignal(signal: TerminalSignal, handler: () -> Unit): AutoCloseable {
    val defaultRegister = {
      check(!closed) { "Backend is closed" }
      val token = signals.add(signal, handler)
      AutoCloseable { signals.remove(signal, token) }
    }
    return onSignalInterceptor?.invoke(signal, defaultRegister) ?: defaultRegister()
  }

  override fun getEnv(name: String): String? = null

  override fun close() {
    closed = true
    signals.clear()
  }
}
