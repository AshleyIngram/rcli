package codes.ingram.rcli.tty

import com.google.common.truth.Truth.assertThat
import java.io.InterruptedIOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class TestTerminalBackendTest {
  @Test
  fun terminalSize_nonPositiveDimensions_throwsIllegalArgument() {
    assertFailsWith<IllegalArgumentException> { TerminalSize(0, 24) }
    assertFailsWith<IllegalArgumentException> { TerminalSize(-5, 24) }
    assertFailsWith<IllegalArgumentException> { TerminalSize(80, 0) }
    assertFailsWith<IllegalArgumentException> { TerminalSize(80, -1) }
  }

  @Test
  fun toMetrics_defaultAndCustomCellSize_mapsExactTerminalMetrics() {
    val defaultMetrics = TerminalSize.DEFAULT.toMetrics()
    assertThat(defaultMetrics.columns).isEqualTo(80)
    assertThat(defaultMetrics.rows).isEqualTo(24)
    assertThat(defaultMetrics.cellPixelWidth).isEqualTo(8f)
    assertThat(defaultMetrics.cellPixelHeight).isEqualTo(16f)
    assertThat(defaultMetrics.density).isEqualTo(1.0f)

    val customMetrics =
      TerminalSize(100, 40).toMetrics(cellWidthPx = 10, cellHeightPx = 20, density = 2.0f)
    assertThat(customMetrics.columns).isEqualTo(100)
    assertThat(customMetrics.rows).isEqualTo(40)
    assertThat(customMetrics.cellPixelWidth).isEqualTo(10f)
    assertThat(customMetrics.cellPixelHeight).isEqualTo(20f)
    assertThat(customMetrics.density).isEqualTo(2.0f)

    assertFailsWith<IllegalArgumentException> { TerminalSize.DEFAULT.toMetrics(cellWidthPx = 0) }
    assertFailsWith<IllegalArgumentException> { TerminalSize.DEFAULT.toMetrics(cellHeightPx = -1) }
    assertFailsWith<IllegalArgumentException> { TerminalSize.DEFAULT.toMetrics(density = 0f) }
  }

  @Test
  fun readByte_queuedUtf8AndBinaryBytes_returnsUnsignedBytesInFifoOrder() {
    TestTerminalBackend().use { backend ->
      backend.pushInput(byteArrayOf(0x03, 0x1B, 0xFF.toByte(), 0x80.toByte()))
      backend.pushInput("中")

      val expected = listOf(0x03, 0x1B, 0xFF, 0x80, 0xE4, 0xB8, 0xAD)
      val actual = List(expected.size) { backend.readByte(50L) }
      assertThat(actual).isEqualTo(expected)
    }
  }

  @Test
  fun readByte_emptyQueue_returnsTimeoutWithinBounds() {
    TestTerminalBackend().use { backend ->
      val startNanos = System.nanoTime()
      val result = backend.readByte(25L)
      val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

      assertThat(result).isEqualTo(TerminalBackend.READ_TIMEOUT)
      assertThat(elapsedMs).isAtLeast(15L)
      assertThat(elapsedMs).isLessThan(1_000L)
    }
  }

  @Test
  fun readByte_nonPositiveTimeout_throwsIllegalArgument() {
    val backend = TestTerminalBackend()
    assertFailsWith<IllegalArgumentException> { backend.readByte(0L) }
    assertFailsWith<IllegalArgumentException> { backend.readByte(-10L) }

    backend.close()
    assertFailsWith<IllegalArgumentException> { backend.readByte(0L) }
    assertFailsWith<IllegalArgumentException> { backend.readByte(-1L) }
  }

  @Test
  fun readByte_concurrentPushInput_wakesImmediatelyWithData() {
    TestTerminalBackend().use { backend ->
      val started = CountDownLatch(1)
      val result = AtomicInteger(Int.MIN_VALUE)
      val startNanos = System.nanoTime()
      val reader = Thread {
        started.countDown()
        result.set(backend.readByte(5_000L))
      }
        .apply { start() }

      assertThat(started.await(1, TimeUnit.SECONDS)).isTrue()
      Thread.sleep(25L)
      backend.pushInput("X")
      reader.join(2_000L)
      val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

      assertThat(reader.isAlive).isFalse()
      assertThat(result.get()).isEqualTo('X'.code)
      assertThat(elapsedMs).isLessThan(1_500L)
    }
  }

  @Test
  fun readByte_pushEofAfterQueuedBytes_drainsThenReturnsEofRepeatedly() {
    TestTerminalBackend().use { backend ->
      backend.pushInput("AB")
      backend.pushEof()

      assertThat(backend.readByte(50L)).isEqualTo('A'.code)
      assertThat(backend.readByte(50L)).isEqualTo('B'.code)
      assertThat(backend.readByte(50L)).isEqualTo(TerminalBackend.READ_EOF)
      assertThat(backend.readByte(50L)).isEqualTo(TerminalBackend.READ_EOF)
      assertFailsWith<IllegalStateException> { backend.pushInput("C") }
    }
  }

  @Test
  fun readByte_concurrentPushEof_wakesImmediatelyWithEof() {
    TestTerminalBackend().use { backend ->
      val started = CountDownLatch(1)
      val result = AtomicInteger(Int.MIN_VALUE)
      val startNanos = System.nanoTime()
      val reader = Thread {
        started.countDown()
        result.set(backend.readByte(5_000L))
      }
        .apply { start() }

      assertThat(started.await(1, TimeUnit.SECONDS)).isTrue()
      Thread.sleep(25L)
      backend.pushEof()
      reader.join(2_000L)
      val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

      assertThat(reader.isAlive).isFalse()
      assertThat(result.get()).isEqualTo(TerminalBackend.READ_EOF)
      assertThat(elapsedMs).isLessThan(1_500L)
    }
  }

  @Test
  fun readByte_concurrentClose_wakesImmediatelyWithEof() {
    val backend = TestTerminalBackend()
    val started = CountDownLatch(1)
    val result = AtomicInteger(Int.MIN_VALUE)
    val startNanos = System.nanoTime()
    val reader = Thread {
      started.countDown()
      result.set(backend.readByte(5_000L))
    }
      .apply { start() }

    assertThat(started.await(1, TimeUnit.SECONDS)).isTrue()
    Thread.sleep(25L)
    backend.close()
    reader.join(2_000L)
    val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

    assertThat(reader.isAlive).isFalse()
    assertThat(result.get()).isEqualTo(TerminalBackend.READ_EOF)
    assertThat(elapsedMs).isLessThan(1_500L)
  }

  @Test
  fun readByte_interruptedThread_throwsInterruptedIoAndPreservesInterruptFlag() {
    TestTerminalBackend().use { backend ->
      val started = CountDownLatch(1)
      val thrown = AtomicReference<Throwable?>()
      val flagPreserved = AtomicBoolean(false)
      val reader = Thread {
        started.countDown()
        try {
          backend.readByte(5_000L)
        } catch (e: InterruptedIOException) {
          thrown.set(e)
          flagPreserved.set(Thread.currentThread().isInterrupted)
        }
      }
        .apply { start() }

      assertThat(started.await(1, TimeUnit.SECONDS)).isTrue()
      Thread.sleep(25L)
      reader.interrupt()
      reader.join(2_000L)

      assertThat(reader.isAlive).isFalse()
      assertThat(thrown.get()).isInstanceOf(InterruptedIOException::class.java)
      assertThat(thrown.get()?.cause).isInstanceOf(InterruptedException::class.java)
      assertThat(flagPreserved.get()).isTrue()
    }
  }

  @Test
  fun write_withAutoResponderAndOnWrite_capturesOutputAndEnqueuesResponse() {
    val observedChunks = mutableListOf<String>()
    val backend =
      TestTerminalBackend(
        autoResponder = { bytes ->
          val text = bytes.toString(StandardCharsets.UTF_8)
          if (text == "\u001b[c") "\u001b[?62;c".toByteArray(StandardCharsets.UTF_8) else null
        },
        onWrite = { bytes ->
          observedChunks.add(bytes.toString(StandardCharsets.UTF_8))
          bytes.fill(0) // Mutating defensive copy must not corrupt captured output.
        },
      )

    backend.use {
      it.write("hello")
      assertThat(it.readByte(15L)).isEqualTo(TerminalBackend.READ_TIMEOUT)

      it.write("\u001b[c")
      val response = "\u001b[?62;c".toByteArray(StandardCharsets.UTF_8)
      val actual = List(response.size) { _ -> it.readByte(50L) }
      assertThat(actual).isEqualTo(response.map { b -> b.toInt() and 0xFF })
      assertThat(it.writtenText()).isEqualTo("hello\u001b[c")
      assertThat(observedChunks).containsExactly("hello", "\u001b[c").inOrder()
    }
  }

  @Test
  fun write_clearOutputAndFlush_tracksBytesAndFlushCount() {
    val writeCallbacks = AtomicInteger(0)
    TestTerminalBackend(onWrite = { writeCallbacks.incrementAndGet() }).use { backend ->
      backend.write(ByteArray(0))
      assertThat(writeCallbacks.get()).isEqualTo(0)

      backend.write("abc")
      backend.flush()
      backend.write(byteArrayOf(0x1B, 'X'.code.toByte()))
      backend.flush()

      assertThat(backend.writtenBytes())
        .isEqualTo(
          byteArrayOf(
            'a'.code.toByte(),
            'b'.code.toByte(),
            'c'.code.toByte(),
            0x1B,
            'X'.code.toByte(),
          ),
        )
      assertThat(backend.writtenText()).isEqualTo("abc\u001bX")
      assertThat(backend.flushCount).isEqualTo(2)
      assertThat(writeCallbacks.get()).isEqualTo(2)

      backend.clearOutput()
      assertThat(backend.writtenBytes()).isEmpty()
      assertThat(backend.flushCount).isEqualTo(2)
    }
  }

  @Test
  fun rawMode_repeatedEnterExitAndClose_tracksTransitionsIdempotently() {
    val backend = TestTerminalBackend()
    assertThat(backend.isRawMode).isFalse()
    assertThat(backend.rawModeTransitions).isEqualTo(0)

    backend.enterRawMode()
    backend.enterRawMode()
    assertThat(backend.isRawMode).isTrue()
    assertThat(backend.rawModeTransitions).isEqualTo(1)

    backend.exitRawMode()
    backend.exitRawMode()
    assertThat(backend.isRawMode).isFalse()
    assertThat(backend.rawModeTransitions).isEqualTo(2)

    backend.enterRawMode()
    assertThat(backend.rawModeTransitions).isEqualTo(3)
    backend.close()
    assertThat(backend.isRawMode).isFalse()
    assertThat(backend.isClosed).isTrue()
    assertThat(backend.rawModeTransitions).isEqualTo(4)

    backend.close()
    assertThat(backend.rawModeTransitions).isEqualTo(4)
  }

  @Test
  fun resize_emitSignalEnabledAndDisabled_updatesSizeAndControlsWinch() {
    TestTerminalBackend().use { backend ->
      val seenSizes = mutableListOf<TerminalSize>()
      val selfRemovingFired = AtomicInteger(0)
      val handleRef = AtomicReference<AutoCloseable>()
      handleRef.set(
        backend.onSignal(TerminalSignal.WINCH) {
          selfRemovingFired.incrementAndGet()
          handleRef.get().close()
        },
      )
      val persistentHandle =
        backend.onSignal(TerminalSignal.WINCH) { seenSizes.add(backend.size()) }

      backend.resize(120, 40, emitSignal = true)
      assertThat(backend.size()).isEqualTo(TerminalSize(120, 40))
      assertThat(selfRemovingFired.get()).isEqualTo(1)
      assertThat(seenSizes).containsExactly(TerminalSize(120, 40))

      backend.resize(100, 30, emitSignal = false)
      assertThat(backend.size()).isEqualTo(TerminalSize(100, 30))
      assertThat(seenSizes).containsExactly(TerminalSize(120, 40))

      backend.resize(90, 25, emitSignal = true)
      assertThat(selfRemovingFired.get()).isEqualTo(1)
      assertThat(seenSizes).containsExactly(TerminalSize(120, 40), TerminalSize(90, 25)).inOrder()
      persistentHandle.close()
    }
  }

  @Test
  fun resize_invalidDimensions_throwsIllegalArgumentWithoutFiringListeners() {
    TestTerminalBackend(initialSize = TerminalSize(80, 24)).use { backend ->
      val fired = AtomicInteger(0)
      backend.onSignal(TerminalSignal.WINCH) { fired.incrementAndGet() }

      assertFailsWith<IllegalArgumentException> { backend.resize(0, 24) }
      assertFailsWith<IllegalArgumentException> { backend.resize(80, -1) }
      assertThat(backend.size()).isEqualTo(TerminalSize(80, 24))
      assertThat(fired.get()).isEqualTo(0)
    }
  }

  @Test
  fun sendSignal_duplicateLambdaRegistrations_unregistersByIdentity() {
    TestTerminalBackend().use { backend ->
      val count = AtomicInteger(0)
      val sharedListener = {
        count.incrementAndGet()
        Unit
      }
      val first = backend.onSignal(TerminalSignal.INT, sharedListener)
      val second = backend.onSignal(TerminalSignal.INT, sharedListener)

      backend.sendSignal(TerminalSignal.INT)
      assertThat(count.get()).isEqualTo(2)

      first.close()
      first.close()
      backend.sendSignal(TerminalSignal.INT)
      assertThat(count.get()).isEqualTo(3)

      second.close()
      backend.sendSignal(TerminalSignal.INT)
      assertThat(count.get()).isEqualTo(3)
    }
  }

  @Test
  fun sendSignal_firstListenerThrows_stillInvokesSecondListener() {
    TestTerminalBackend().use { backend ->
      val firstCalls = AtomicInteger(0)
      val secondCalls = AtomicInteger(0)
      backend.onSignal(TerminalSignal.WINCH) {
        firstCalls.incrementAndGet()
        error("boom in listener 1")
      }
      backend.onSignal(TerminalSignal.WINCH) { secondCalls.incrementAndGet() }

      assertFailsWith<IllegalStateException> { backend.sendSignal(TerminalSignal.WINCH) }
      assertThat(firstCalls.get()).isEqualTo(1)
      assertThat(secondCalls.get()).isEqualTo(1)
    }

    val closingBackend = TestTerminalBackend()
    val afterCloseCalls = AtomicInteger(0)
    closingBackend.onSignal(TerminalSignal.WINCH) { closingBackend.close() }
    closingBackend.onSignal(TerminalSignal.WINCH) { afterCloseCalls.incrementAndGet() }
    closingBackend.sendSignal(TerminalSignal.WINCH)
    assertThat(closingBackend.isClosed).isTrue()
    assertThat(afterCloseCalls.get()).isEqualTo(0)
  }

  @Test
  fun sendSignal_multipleListenersThrow_rethrowsFirstWithSecondSuppressed() {
    TestTerminalBackend().use { backend ->
      val order = mutableListOf<Int>()
      backend.onSignal(TerminalSignal.WINCH) {
        order.add(1)
        error("first-boom")
      }
      backend.onSignal(TerminalSignal.WINCH) {
        order.add(2)
        throw IllegalArgumentException("second-boom")
      }
      backend.onSignal(TerminalSignal.WINCH) { order.add(3) }

      val thrown =
        assertFailsWith<IllegalStateException> { backend.sendSignal(TerminalSignal.WINCH) }
      assertThat(thrown.message).isEqualTo("first-boom")
      assertThat(thrown.suppressedExceptions).hasSize(1)
      assertThat(thrown.suppressedExceptions.single())
        .isInstanceOf(IllegalArgumentException::class.java)
      assertThat(thrown.suppressedExceptions.single().message).isEqualTo("second-boom")
      assertThat(order).containsExactly(1, 2, 3).inOrder()
    }
  }

  @Test
  fun runAll_largeActionList_executesIterativelyWithoutStackOverflow() {
    val executed = AtomicInteger(0)
    runAll(List(10_000) { { executed.incrementAndGet() } })
    assertThat(executed.get()).isEqualTo(10_000)

    var stoppedAt = 0
    runAll(List(100) { { stoppedAt++ } }, stop = { stoppedAt >= 5 })
    assertThat(stoppedAt).isEqualTo(5)
  }

  @Test
  fun getEnv_configuredAndMissingKeys_returnsDefensiveCopyOrNull() {
    val source = mutableMapOf("COLORTERM" to "truecolor", "TERM" to "xterm-kitty")
    TestTerminalBackend(env = source).use { backend ->
      source["COLORTERM"] = "mutated"
      source["EXTRA"] = "injected"

      assertThat(backend.getEnv("COLORTERM")).isEqualTo("truecolor")
      assertThat(backend.getEnv("TERM")).isEqualTo("xterm-kitty")
      assertThat(backend.getEnv("EXTRA")).isNull()
      assertThat(backend.getEnv("MISSING")).isNull()
    }
  }

  @Test
  fun close_afterCloseOperations_enforcesClosedContractAndIsIdempotent() {
    val signalFired = AtomicInteger(0)
    val backend = TestTerminalBackend()
    backend.onSignal(TerminalSignal.WINCH) { signalFired.incrementAndGet() }
    backend.write("saved")
    backend.close()
    backend.close()

    assertThat(backend.isClosed).isTrue()
    assertThat(backend.writtenText()).isEqualTo("saved")
    assertThat(backend.readByte(10L)).isEqualTo(TerminalBackend.READ_EOF)
    backend.exitRawMode()
    assertThat(backend.isRawMode).isFalse()

    assertFailsWith<IllegalStateException> { backend.size() }
    assertFailsWith<IllegalStateException> { backend.write("x") }
    assertFailsWith<IllegalStateException> { backend.flush() }
    assertFailsWith<IllegalStateException> { backend.enterRawMode() }
    assertFailsWith<IllegalStateException> { backend.onSignal(TerminalSignal.INT) {} }
    assertFailsWith<IllegalStateException> { backend.pushInput("x") }
    assertFailsWith<IllegalStateException> { backend.pushEof() }
    assertFailsWith<IllegalStateException> { backend.resize(90, 30) }
    assertFailsWith<IllegalStateException> { backend.sendSignal(TerminalSignal.WINCH) }
    assertThat(signalFired.get()).isEqualTo(0)
  }
}
