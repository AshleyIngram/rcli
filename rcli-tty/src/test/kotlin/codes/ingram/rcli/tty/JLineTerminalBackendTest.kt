package codes.ingram.rcli.tty

import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOError
import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.io.UncheckedIOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertFailsWith
import org.jline.terminal.Attributes
import org.jline.terminal.Size
import org.jline.terminal.Terminal
import org.jline.utils.NonBlockingInputStream
import org.junit.jupiter.api.Test

class JLineTerminalBackendTest {
  @Test
  fun size_zeroReportedByDumbTerminal_fallsBackToDefaultSize() {
    val terminal = createDumbTerminal()
    val fallback = TerminalSize(96, 30)
    JLineTerminalBackend(terminal, defaultSize = fallback, shutdownHookRegistry = null).use {
      backend ->
      assertThat(backend.size()).isEqualTo(fallback)

      terminal.size = Size.of(120, 42)
      assertThat(backend.size()).isEqualTo(TerminalSize(120, 42))
    }
  }

  @Test
  fun enterRawMode_canonicalTerminal_disablesCanonicalEchoAndIsig() {
    val terminal = createDumbTerminal(seedCanonicalFlags = true)
    JLineTerminalBackend(terminal, shutdownHookRegistry = null).use { backend ->
      assertThat(backend.isRawMode).isFalse()

      backend.enterRawMode()
      assertThat(backend.isRawMode).isTrue()
      val attrs = terminal.attributes
      assertThat(attrs.getLocalFlag(Attributes.LocalFlag.ICANON)).isFalse()
      assertThat(attrs.getLocalFlag(Attributes.LocalFlag.ECHO)).isFalse()
      assertThat(attrs.getLocalFlag(Attributes.LocalFlag.IEXTEN)).isFalse()
      assertThat(attrs.getLocalFlag(Attributes.LocalFlag.ISIG)).isFalse()
      assertThat(attrs.getInputFlag(Attributes.InputFlag.IXON)).isFalse()
      assertThat(attrs.getInputFlag(Attributes.InputFlag.ICRNL)).isFalse()
      assertThat(attrs.getControlChar(Attributes.ControlChar.VMIN)).isEqualTo(1)
      assertThat(attrs.getControlChar(Attributes.ControlChar.VTIME)).isEqualTo(0)
    }
  }

  @Test
  fun enterRawMode_calledTwice_preservesOriginalAttributesOnExit() {
    val terminal = createDumbTerminal(seedCanonicalFlags = true)
    JLineTerminalBackend(terminal, shutdownHookRegistry = null).use { backend ->
      backend.enterRawMode()
      backend.enterRawMode()
      assertThat(backend.isRawMode).isTrue()

      backend.exitRawMode()
      backend.exitRawMode()
      assertThat(backend.isRawMode).isFalse()

      val restored = terminal.attributes
      assertThat(restored.getLocalFlag(Attributes.LocalFlag.ICANON)).isTrue()
      assertThat(restored.getLocalFlag(Attributes.LocalFlag.ECHO)).isTrue()
      assertThat(restored.getLocalFlag(Attributes.LocalFlag.ISIG)).isTrue()
      assertThat(restored.getInputFlag(Attributes.InputFlag.IXON)).isTrue()
      assertThat(restored.getInputFlag(Attributes.InputFlag.ICRNL)).isTrue()
    }
  }

  @Test
  fun exitRawMode_whenNotInRawMode_leavesAttributesUntouched() {
    val terminal = ObservingDumbTerminal(seedCanonicalFlags = true)
    JLineTerminalBackend(terminal, shutdownHookRegistry = null).use { backend ->
      terminal.events.clear()
      backend.exitRawMode()
      assertThat(terminal.events).isEmpty()
      assertThat(backend.isRawMode).isFalse()
    }
  }

  @Test
  fun exitRawMode_setAttributesThrows_preservesRawModeForCloseRetry() {
    val terminal = ObservingDumbTerminal(seedCanonicalFlags = true)
    val backend = JLineTerminalBackend(terminal, shutdownHookRegistry = null)
    backend.enterRawMode()
    terminal.events.clear()

    var failNext = true
    terminal.setAttributesFailure = {
      if (failNext) {
        failNext = false
        IOError(IOException("transient tty error"))
      } else {
        null
      }
    }

    assertFailsWith<IOError> { backend.exitRawMode() }
    assertThat(backend.isRawMode).isTrue()

    backend.close()
    assertThat(backend.isRawMode).isFalse()
    assertThat(backend.isClosed).isTrue()
    assertThat(terminal.events).contains("setAttributes(icanon=true,echo=true,isig=true)")
  }

  @Test
  fun readByte_streamWithHighBytesAndCtrlC_returnsUnsignedBytesThenEof() {
    val payload =
      byteArrayOf(0x03, 0x1B, 0xE2.toByte(), 0x82.toByte(), 0xAC.toByte(), 0xFF.toByte())
    val terminal =
      createDumbTerminal(input = ByteArrayInputStream(payload), seedCanonicalFlags = true)
    JLineTerminalBackend(terminal, shutdownHookRegistry = null).use { backend ->
      backend.enterRawMode()
      val actual = List(payload.size) { backend.readByte(200L) }
      assertThat(actual).isEqualTo(listOf(0x03, 0x1B, 0xE2, 0x82, 0xAC, 0xFF))
      assertThat(backend.readByte(200L)).isEqualTo(TerminalBackend.READ_EOF)
    }
  }

  @Test
  fun readByte_idlePipe_returnsTimeoutThenLiveByteThenEof() {
    val pipeOut = PipedOutputStream()
    val pipeIn = PipedInputStream(pipeOut)
    try {
      val terminal = createDumbTerminal(input = pipeIn)
      JLineTerminalBackend(terminal, shutdownHookRegistry = null).use { backend ->
        val startNanos = System.nanoTime()
        val timedOut = backend.readByte(30L)
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
        assertThat(timedOut).isEqualTo(TerminalBackend.READ_TIMEOUT)
        assertThat(elapsedMs).isLessThan(1_000L)

        pipeOut.write('Q'.code)
        pipeOut.flush()
        assertThat(backend.readByte(500L)).isEqualTo('Q'.code)

        pipeOut.close()
        assertThat(backend.readByte(500L)).isEqualTo(TerminalBackend.READ_EOF)
      }
    } finally {
      pipeOut.close()
      pipeIn.close()
    }
  }

  @Test
  fun readByte_concurrentClose_wakesPromptlyWithEof() {
    val pipeOut = PipedOutputStream()
    val pipeIn = PipedInputStream(pipeOut)
    try {
      val terminal = ObservingDumbTerminal(input = pipeIn)
      val backend = JLineTerminalBackend(terminal, shutdownHookRegistry = null)
      val started = CountDownLatch(1)
      val result = AtomicInteger(Int.MIN_VALUE)
      val startNanos = System.nanoTime()
      val reader = Thread {
        started.countDown()
        result.set(backend.readByte(5_000L))
      }
        .apply { start() }

      assertThat(started.await(1, TimeUnit.SECONDS)).isTrue()
      Thread.sleep(30L)
      backend.close()
      reader.join(2_000L)
      val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

      assertThat(reader.isAlive).isFalse()
      assertThat(result.get()).isEqualTo(TerminalBackend.READ_EOF)
      assertThat(elapsedMs).isLessThan(1_500L)
      assertThat(terminal.events.indexOf("doClose"))
        .isLessThan(terminal.events.indexOf("inputShutdown"))
    } finally {
      pipeOut.close()
      pipeIn.close()
    }

    val raceTerminal = ObservingDumbTerminal()
    val raceBackendRef = AtomicReference<JLineTerminalBackend>()
    raceTerminal.readOverride = {
      raceBackendRef.get().close()
      NonBlockingInputStream.READ_EXPIRED
    }
    val raceBackend = JLineTerminalBackend(raceTerminal, shutdownHookRegistry = null)
    raceBackendRef.set(raceBackend)
    assertThat(raceBackend.readByte(100L)).isEqualTo(TerminalBackend.READ_EOF)
  }

  @Test
  fun readByte_nonPositiveTimeout_throwsIllegalArgument() {
    val terminal = createDumbTerminal()
    val backend = JLineTerminalBackend(terminal, shutdownHookRegistry = null)
    assertFailsWith<IllegalArgumentException> { backend.readByte(0L) }
    assertFailsWith<IllegalArgumentException> { backend.readByte(-5L) }

    backend.close()
    assertFailsWith<IllegalArgumentException> { backend.readByte(0L) }
    assertFailsWith<IllegalArgumentException> { backend.readByte(-1L) }
  }

  @Test
  fun writeAndFlush_utf8AndRawBytes_deliversExactPayload() {
    val out = ByteArrayOutputStream()
    val terminal = createDumbTerminal(output = out)
    JLineTerminalBackend(terminal, shutdownHookRegistry = null).use { backend ->
      backend.write(ByteArray(0))
      backend.write("\u001b[2JHello 中")
      backend.write(byteArrayOf(0x1B, '['.code.toByte(), 'c'.code.toByte()))
      backend.flush()

      val expected = "\u001b[2JHello 中\u001b[c".toByteArray(StandardCharsets.UTF_8)
      assertThat(out.toByteArray()).isEqualTo(expected)
    }
  }

  @Test
  fun onSignal_winchAndIntRaised_invokesActiveHandlersAndRestoresPrevious() {
    val terminal = createDumbTerminal()
    val priorWinch = AtomicInteger(0)
    val priorInt = AtomicInteger(0)
    terminal.handle(Terminal.Signal.WINCH) { priorWinch.incrementAndGet() }
    terminal.handle(Terminal.Signal.INT) { priorInt.incrementAndGet() }

    JLineTerminalBackend(terminal, shutdownHookRegistry = null).use { backend ->
      val winchCount = AtomicInteger(0)
      val intCount = AtomicInteger(0)
      val sharedWinch = {
        winchCount.incrementAndGet()
        Unit
      }
      val firstWinch = backend.onSignal(TerminalSignal.WINCH, sharedWinch)
      val secondWinch = backend.onSignal(TerminalSignal.WINCH, sharedWinch)
      val intHandle = backend.onSignal(TerminalSignal.INT) { intCount.incrementAndGet() }

      terminal.raise(Terminal.Signal.WINCH)
      terminal.raise(Terminal.Signal.INT)
      assertThat(winchCount.get()).isEqualTo(2)
      assertThat(intCount.get()).isEqualTo(1)
      assertThat(priorWinch.get()).isEqualTo(0)
      assertThat(priorInt.get()).isEqualTo(0)

      firstWinch.close()
      firstWinch.close()
      terminal.raise(Terminal.Signal.WINCH)
      assertThat(winchCount.get()).isEqualTo(3)
      assertThat(priorWinch.get()).isEqualTo(0)

      secondWinch.close()
      intHandle.close()
      terminal.raise(Terminal.Signal.WINCH)
      terminal.raise(Terminal.Signal.INT)
      assertThat(winchCount.get()).isEqualTo(3)
      assertThat(intCount.get()).isEqualTo(1)
      assertThat(priorWinch.get()).isEqualTo(1)
      assertThat(priorInt.get()).isEqualTo(1)
    }
  }

  @Test
  fun onSignal_firstListenerThrows_stillInvokesSecondListener() {
    val terminal = createDumbTerminal()
    JLineTerminalBackend(terminal, shutdownHookRegistry = null).use { backend ->
      val firstCalls = AtomicInteger(0)
      val secondCalls = AtomicInteger(0)
      backend.onSignal(TerminalSignal.WINCH) {
        firstCalls.incrementAndGet()
        error("boom in first listener")
      }
      backend.onSignal(TerminalSignal.WINCH) { secondCalls.incrementAndGet() }

      assertFailsWith<IllegalStateException> { terminal.raise(Terminal.Signal.WINCH) }
      assertThat(firstCalls.get()).isEqualTo(1)
      assertThat(secondCalls.get()).isEqualTo(1)
    }

    val closeTerminal = createDumbTerminal()
    val closeBackend = JLineTerminalBackend(closeTerminal, shutdownHookRegistry = null)
    val afterCloseCalls = AtomicInteger(0)
    closeBackend.onSignal(TerminalSignal.WINCH) { closeBackend.close() }
    closeBackend.onSignal(TerminalSignal.WINCH) { afterCloseCalls.incrementAndGet() }
    closeTerminal.raise(Terminal.Signal.WINCH)
    assertThat(closeBackend.isClosed).isTrue()
    assertThat(afterCloseCalls.get()).isEqualTo(0)
  }

  @Test
  fun onSignal_multipleListenersThrow_rethrowsFirstWithSecondSuppressed() {
    val terminal = createDumbTerminal()
    JLineTerminalBackend(terminal, shutdownHookRegistry = null).use { backend ->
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

      val thrown = assertFailsWith<IllegalStateException> { terminal.raise(Terminal.Signal.WINCH) }
      assertThat(thrown.message).isEqualTo("first-boom")
      assertThat(thrown.suppressedExceptions).hasSize(1)
      assertThat(thrown.suppressedExceptions.single())
        .isInstanceOf(IllegalArgumentException::class.java)
      assertThat(thrown.suppressedExceptions.single().message).isEqualTo("second-boom")
      assertThat(order).containsExactly(1, 2, 3).inOrder()
    }
  }

  @Test
  fun onSignal_concurrentUnregisterAndClose_restoresPreviousHandlerExactlyOnce() {
    repeat(200) {
      val terminal = ObservingDumbTerminal()
      val priorCalls = AtomicInteger(0)
      val previousHandler = Terminal.SignalHandler { priorCalls.incrementAndGet() }
      terminal.handle(Terminal.Signal.WINCH, previousHandler)

      val restoreCount = AtomicInteger(0)
      terminal.onHandle = { signal, handler ->
        if (signal == Terminal.Signal.WINCH && handler === previousHandler) {
          restoreCount.incrementAndGet()
        }
      }

      val backend = JLineTerminalBackend(terminal, shutdownHookRegistry = null)
      val backendCalls = AtomicInteger(0)
      val registration = backend.onSignal(TerminalSignal.WINCH) { backendCalls.incrementAndGet() }
      val barrier = CyclicBarrier(2)
      val threadError = AtomicReference<Throwable?>()

      val unsubscriber = Thread {
        try {
          barrier.await(2, TimeUnit.SECONDS)
          registration.close()
        } catch (t: Throwable) {
          threadError.compareAndSet(null, t)
        }
      }
      val closer = Thread {
        try {
          barrier.await(2, TimeUnit.SECONDS)
          backend.close()
        } catch (t: Throwable) {
          threadError.compareAndSet(null, t)
        }
      }

      unsubscriber.start()
      closer.start()
      unsubscriber.join(2_000L)
      closer.join(2_000L)

      assertThat(unsubscriber.isAlive).isFalse()
      assertThat(closer.isAlive).isFalse()
      assertThat(threadError.get()).isNull()
      assertThat(restoreCount.get()).isEqualTo(1)

      terminal.raise(Terminal.Signal.WINCH)
      assertThat(priorCalls.get()).isEqualTo(1)
      assertThat(backendCalls.get()).isEqualTo(0)
    }
  }

  @Test
  fun getEnv_injectedLookup_returnsValueOrNull() {
    val terminal = createDumbTerminal()
    val env = mapOf("TERM" to "xterm-256color", "COLORTERM" to "truecolor")
    JLineTerminalBackend(terminal, envLookup = env::get, shutdownHookRegistry = null).use { backend
      ->
      assertThat(backend.getEnv("TERM")).isEqualTo("xterm-256color")
      assertThat(backend.getEnv("COLORTERM")).isEqualTo("truecolor")
      assertThat(backend.getEnv("ABSENT")).isNull()
    }
  }

  @Test
  fun close_whileInRawMode_restoresAttributesAndHandlersBeforeClosingOnce() {
    val terminal = ObservingDumbTerminal(seedCanonicalFlags = true)
    val priorWinch = AtomicInteger(0)
    terminal.handle(Terminal.Signal.WINCH) { priorWinch.incrementAndGet() }

    val backend = JLineTerminalBackend(terminal, shutdownHookRegistry = null)
    val backendWinch = AtomicInteger(0)
    backend.onSignal(TerminalSignal.WINCH) { backendWinch.incrementAndGet() }
    backend.enterRawMode()
    terminal.events.clear()

    backend.close()
    backend.close()

    assertThat(backend.isClosed).isTrue()
    assertThat(backend.isRawMode).isFalse()
    val restoreIdx = terminal.events.indexOf("setAttributes(icanon=true,echo=true,isig=true)")
    val closeIdx = terminal.events.indexOf("doClose")
    val shutdownIdx = terminal.events.indexOf("inputShutdown")
    assertThat(restoreIdx).isAtLeast(0)
    assertThat(closeIdx).isGreaterThan(restoreIdx)
    assertThat(shutdownIdx).isGreaterThan(closeIdx)
    assertThat(terminal.events.count { it == "doClose" }).isEqualTo(1)
    assertThat(terminal.trackedInput.shutdownCount.get()).isEqualTo(1)

    terminal.raise(Terminal.Signal.WINCH)
    assertThat(backendWinch.get()).isEqualTo(0)
    assertThat(priorWinch.get()).isEqualTo(1)
  }

  @Test
  fun close_shutdownHookLifecycle_registersOnInitAndDeregistersOnce() {
    val registry = RecordingShutdownHookRegistry()
    val backend = JLineTerminalBackend(createDumbTerminal(), shutdownHookRegistry = registry)
    assertThat(registry.registered).hasSize(1)
    assertThat(registry.unregistered).isEmpty()

    backend.close()
    backend.close()
    assertThat(registry.unregistered).containsExactly(registry.registered.single())

    val terminal = ObservingDumbTerminal(seedCanonicalFlags = true)
    JLineTerminalBackend(terminal, registerShutdownHook = false).use { noHookBackend ->
      noHookBackend.enterRawMode()
      terminal.events.clear()
    }
    assertThat(terminal.events).contains("setAttributes(icanon=true,echo=true,isig=true)")
    assertThat(terminal.events).contains("doClose")
  }

  @Test
  fun close_registerHookThrowsIllegalState_skipsUnregisterAndRestoresTerminal() {
    val terminal = ObservingDumbTerminal(seedCanonicalFlags = true)
    val registry = RecordingShutdownHookRegistry(throwOnRegister = true)
    val backend = JLineTerminalBackend(terminal, shutdownHookRegistry = registry)
    assertThat(registry.registered).isEmpty()

    backend.enterRawMode()
    terminal.events.clear()
    backend.close()

    assertThat(backend.isClosed).isTrue()
    assertThat(backend.isRawMode).isFalse()
    assertThat(registry.unregistered).isEmpty()
    val restoreIdx = terminal.events.indexOf("setAttributes(icanon=true,echo=true,isig=true)")
    val closeIdx = terminal.events.indexOf("doClose")
    assertThat(restoreIdx).isAtLeast(0)
    assertThat(closeIdx).isGreaterThan(restoreIdx)
  }

  @Test
  fun close_shutdownHookInvoked_restoresAttributesAndClosesWithoutUnregister() {
    val terminal = ObservingDumbTerminal(seedCanonicalFlags = true)
    val registry = RecordingShutdownHookRegistry()
    val backend = JLineTerminalBackend(terminal, shutdownHookRegistry = registry)
    backend.enterRawMode()
    terminal.events.clear()

    registry.registered.single().run()

    assertThat(backend.isClosed).isTrue()
    assertThat(backend.isRawMode).isFalse()
    assertThat(registry.unregistered).isEmpty()
    val restoreIdx = terminal.events.indexOf("setAttributes(icanon=true,echo=true,isig=true)")
    val closeIdx = terminal.events.indexOf("doClose")
    assertThat(restoreIdx).isAtLeast(0)
    assertThat(closeIdx).isGreaterThan(restoreIdx)
  }

  @Test
  fun close_unregisterThrowsIllegalState_stillRestoresAttributesAndClosesTerminal() {
    val terminal = ObservingDumbTerminal(seedCanonicalFlags = true)
    val registry = RecordingShutdownHookRegistry(throwOnUnregister = true)
    val backend = JLineTerminalBackend(terminal, shutdownHookRegistry = registry)
    backend.enterRawMode()
    terminal.events.clear()

    backend.close()

    assertThat(backend.isClosed).isTrue()
    assertThat(backend.isRawMode).isFalse()
    val restoreIdx = terminal.events.indexOf("setAttributes(icanon=true,echo=true,isig=true)")
    val closeIdx = terminal.events.indexOf("doClose")
    assertThat(restoreIdx).isAtLeast(0)
    assertThat(closeIdx).isGreaterThan(restoreIdx)
  }

  @Test
  fun close_setAttributesThrowsIoErrors_stillRestoresSignalsClosesAndUnregisters() {
    val failures = listOf(IOException("attr io"), UncheckedIOException(IOException("unchecked")))
    for (failure in failures) {
      val terminal = ObservingDumbTerminal(seedCanonicalFlags = true)
      val priorWinch = AtomicInteger(0)
      terminal.handle(Terminal.Signal.WINCH) { priorWinch.incrementAndGet() }
      val registry = RecordingShutdownHookRegistry()
      val backend = JLineTerminalBackend(terminal, shutdownHookRegistry = registry)
      backend.onSignal(TerminalSignal.WINCH) {}
      backend.enterRawMode()
      terminal.setAttributesFailure = { failure }

      backend.close()

      assertThat(backend.isClosed).isTrue()
      assertThat(backend.isRawMode).isFalse()
      assertThat(terminal.events.count { it == "doClose" }).isEqualTo(1)
      assertThat(terminal.trackedInput.shutdownCount.get()).isEqualTo(1)
      assertThat(registry.unregistered).containsExactly(registry.registered.single())
      terminal.raise(Terminal.Signal.WINCH)
      assertThat(priorWinch.get()).isEqualTo(1)
    }
  }

  @Test
  fun close_signalRestoreThrowsIoError_stillRestoresOtherSignalsAndCloses() {
    val terminal = ObservingDumbTerminal(seedCanonicalFlags = true)
    val priorInt = AtomicInteger(0)
    val priorWinch = AtomicInteger(0)
    terminal.handle(Terminal.Signal.INT) { priorInt.incrementAndGet() }
    terminal.handle(Terminal.Signal.WINCH) { priorWinch.incrementAndGet() }

    val registry = RecordingShutdownHookRegistry()
    val backend = JLineTerminalBackend(terminal, shutdownHookRegistry = registry)
    backend.onSignal(TerminalSignal.INT) {}
    backend.onSignal(TerminalSignal.WINCH) {}
    terminal.handleFailure = { sig, _ ->
      if (sig == Terminal.Signal.INT) IOError(IOException("int restore failed")) else null
    }
    terminal.closeFailure = { IOException("close failed") }

    assertFailsWith<IOException> { backend.close() }

    assertThat(backend.isClosed).isTrue()
    assertThat(terminal.events.count { it == "doClose" }).isEqualTo(1)
    assertThat(terminal.trackedInput.shutdownCount.get()).isEqualTo(1)
    assertThat(registry.unregistered).containsExactly(registry.registered.single())
    terminal.handleFailure = null
    terminal.raise(Terminal.Signal.WINCH)
    assertThat(priorWinch.get()).isEqualTo(1)

    val nullHandlerTerminal = ObservingDumbTerminal().apply { returnNullPreviousHandler = true }
    val nullBackend = JLineTerminalBackend(nullHandlerTerminal, shutdownHookRegistry = null)
    nullBackend.onSignal(TerminalSignal.WINCH) {}
    nullBackend.close()
    assertThat(nullHandlerTerminal.events.count { it == "doClose" }).isEqualTo(1)
    assertThat(nullHandlerTerminal.trackedInput.shutdownCount.get()).isEqualTo(1)
  }

  @Test
  fun close_shutdownHookThrowsUncheckedAndNormalCloseThrowsMultiple_handlesErrorsConsistently() {
    val hookFailures =
      listOf(
        UncheckedIOException(IOException("unchecked close")),
        IOError(IOException("io error close")),
        IllegalStateException("already closed"),
      )
    for (failure in hookFailures) {
      val terminal = ObservingDumbTerminal(seedCanonicalFlags = true)
      val registry = RecordingShutdownHookRegistry()
      val backend = JLineTerminalBackend(terminal, shutdownHookRegistry = registry)
      backend.enterRawMode()
      terminal.closeFailure = { failure }

      registry.registered.single().run()

      assertThat(backend.isClosed).isTrue()
      assertThat(backend.isRawMode).isFalse()
      assertThat(terminal.trackedInput.shutdownCount.get()).isEqualTo(1)
      assertThat(registry.unregistered).isEmpty()
    }

    val terminal = ObservingDumbTerminal(seedCanonicalFlags = true)
    val registry = RecordingShutdownHookRegistry()
    val backend = JLineTerminalBackend(terminal, shutdownHookRegistry = registry)
    backend.enterRawMode()
    terminal.closeFailure = { IOException("close failed") }
    terminal.shutdownFailure = { IllegalStateException("shutdown failed") }

    val thrown = assertFailsWith<IOException> { backend.close() }
    assertThat(thrown.message).isEqualTo("close failed")
    assertThat(thrown.suppressedExceptions).hasSize(1)
    assertThat(thrown.suppressedExceptions.single()).isInstanceOf(IllegalStateException::class.java)
    assertThat(thrown.suppressedExceptions.single().message).isEqualTo("shutdown failed")
    assertThat(backend.isClosed).isTrue()
    assertThat(backend.isRawMode).isFalse()
    assertThat(registry.unregistered).containsExactly(registry.registered.single())
  }

  @Test
  fun operations_afterClose_rejectMutationsAndReturnEofOnRead() {
    val backend = JLineTerminalBackend(createDumbTerminal(), shutdownHookRegistry = null)
    backend.close()

    assertThat(backend.isClosed).isTrue()
    assertThat(backend.readByte(10L)).isEqualTo(TerminalBackend.READ_EOF)
    backend.exitRawMode()

    assertFailsWith<IllegalStateException> { backend.size() }
    assertFailsWith<IllegalStateException> { backend.write("x") }
    assertFailsWith<IllegalStateException> { backend.flush() }
    assertFailsWith<IllegalStateException> { backend.enterRawMode() }
    assertFailsWith<IllegalStateException> { backend.onSignal(TerminalSignal.INT) {} }
    assertFailsWith<IllegalArgumentException> { backend.readByte(0L) }
  }
}
