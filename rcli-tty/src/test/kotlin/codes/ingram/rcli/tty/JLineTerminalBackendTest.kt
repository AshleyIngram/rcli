package codes.ingram.rcli.tty

import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertFailsWith
import org.jline.terminal.Attributes
import org.jline.terminal.Size
import org.jline.terminal.Terminal
import org.jline.terminal.impl.DumbTerminal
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
  fun write_andFlush_deliversExactUtf8AndRawBytes() {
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
    assertThat(restoreIdx).isAtLeast(0)
    assertThat(closeIdx).isGreaterThan(restoreIdx)
    assertThat(terminal.events.count { it == "doClose" }).isEqualTo(1)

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

    val noHookRegistry = RecordingShutdownHookRegistry()
    JLineTerminalBackend(createDumbTerminal(), shutdownHookRegistry = null).close()
    assertThat(noHookRegistry.registered).isEmpty()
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

  private fun createDumbTerminal(
    input: InputStream = ByteArrayInputStream(ByteArray(0)),
    output: OutputStream = ByteArrayOutputStream(),
    seedCanonicalFlags: Boolean = false,
  ): DumbTerminal =
    DumbTerminal("rcli-test", Terminal.TYPE_DUMB, input, output, StandardCharsets.UTF_8).apply {
      if (seedCanonicalFlags) seedCanonicalAttributes(this)
    }

  private class ObservingDumbTerminal(
    input: InputStream = ByteArrayInputStream(ByteArray(0)),
    output: OutputStream = ByteArrayOutputStream(),
    seedCanonicalFlags: Boolean = false,
  ) : DumbTerminal("rcli-observing", Terminal.TYPE_DUMB, input, output, StandardCharsets.UTF_8) {
    val events = mutableListOf<String>()

    init {
      if (seedCanonicalFlags) seedCanonicalAttributes(this)
    }

    override fun setAttributes(attr: Attributes) {
      val icanon = attr.getLocalFlag(Attributes.LocalFlag.ICANON)
      val echo = attr.getLocalFlag(Attributes.LocalFlag.ECHO)
      val isig = attr.getLocalFlag(Attributes.LocalFlag.ISIG)
      events.add("setAttributes(icanon=$icanon,echo=$echo,isig=$isig)")
      super.setAttributes(attr)
    }

    override fun doClose() {
      events.add("doClose")
      super.doClose()
    }
  }

  private class RecordingShutdownHookRegistry(private val throwOnUnregister: Boolean = false) :
    ShutdownHookRegistry {
    val registered = mutableListOf<Thread>()
    val unregistered = mutableListOf<Thread>()

    override fun register(hook: Thread) {
      registered.add(hook)
    }

    override fun unregister(hook: Thread) {
      unregistered.add(hook)
      check(!throwOnUnregister) { "Shutdown in progress" }
    }
  }
}

private fun seedCanonicalAttributes(terminal: DumbTerminal) {
  val attrs = Attributes(terminal.attributes)
  attrs.setLocalFlag(Attributes.LocalFlag.ICANON, true)
  attrs.setLocalFlag(Attributes.LocalFlag.ECHO, true)
  attrs.setLocalFlag(Attributes.LocalFlag.IEXTEN, true)
  attrs.setLocalFlag(Attributes.LocalFlag.ISIG, true)
  attrs.setInputFlag(Attributes.InputFlag.IXON, true)
  attrs.setInputFlag(Attributes.InputFlag.ICRNL, true)
  terminal.attributes = attrs
}
