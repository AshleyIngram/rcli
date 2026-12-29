package codes.ingram.rcli.tty

import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.RcProfiles
import androidx.compose.remote.core.RemoteClock
import androidx.compose.remote.core.WireBuffer
import androidx.compose.remote.core.operations.DrawText
import androidx.compose.remote.core.operations.Header
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.operations.TextData
import androidx.compose.remote.core.operations.WakeIn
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
import codes.ingram.rcli.ansi.emit.StandardFrameEmitter
import codes.ingram.rcli.core.context.DefaultBitmapLoader
import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.KeyModifiers
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.ProfileCapabilities
import codes.ingram.rcli.core.profile.SupportLevel
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalFrameEmitter
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.io.UncheckedIOException
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.jline.terminal.impl.DumbTerminal
import org.junit.jupiter.api.Test

class TerminalSessionTest {

  @Test
  fun run_fullscreenLifecycleAndExit_emitsSetupModesAndRestoresInReverseOrder() = runBlocking {
    val backend = runUntilText(encodeTextDocument("HELLO"), "HELLO")
    val out = backend.writtenText()
    val enterIdx = out.indexOf("\u001B[?1049h\u001B[2J\u001B[H\u001B[?25l")
    val mouseOnIdx = out.indexOf("\u001B[?1000h\u001B[?1002h\u001B[?1006h")
    val pasteOnIdx = out.indexOf("\u001B[?2004h")
    val helloIdx = out.indexOf("HELLO")
    val pasteOffIdx = out.indexOf("\u001B[?2004l")
    val mouseOffIdx = out.indexOf("\u001B[?1006l\u001B[?1002l\u001B[?1000l")
    val restoreIdx = out.indexOf("\u001B[0m\u001B[?25h\u001B[?1049l")

    assertThat(enterIdx).isAtLeast(0)
    assertThat(mouseOnIdx).isGreaterThan(enterIdx)
    assertThat(pasteOnIdx).isGreaterThan(mouseOnIdx)
    assertThat(helloIdx).isGreaterThan(pasteOnIdx)
    assertThat(pasteOffIdx).isGreaterThan(helloIdx)
    assertThat(mouseOffIdx).isGreaterThan(pasteOffIdx)
    assertThat(restoreIdx).isGreaterThan(mouseOffIdx)
    assertThat(backend.isRawMode).isFalse()
    assertThat(backend.rawModeTransitions).isEqualTo(2)
    assertThat(backend.isClosed).isFalse()

    // Negative control: pre-existing raw mode is preserved on teardown.
    val preRaw =
      TestTerminalBackend(initialSize = TerminalSize(20, 4)).apply {
        enterRawMode()
        pushEof()
      }
    newSession(preRaw, noProbeConfig()).use { it.run() }
    assertThat(preRaw.isRawMode).isTrue()
    assertThat(preRaw.rawModeTransitions).isEqualTo(1)
  }

  @Test
  fun run_inlineModeKeepAndClearOnExit_omitsAltScreenAndRespectsClearFlag() = runBlocking {
    val keepOut =
      runUntilText(
          encodeTextDocument("INLINE"),
          "INLINE",
          noProbeConfig(mode = TerminalSessionMode.Inline(rows = 4, clearOnExit = false)),
          size = TerminalSize(20, 10),
        )
        .writtenText()
    assertThat(keepOut).doesNotContain("\u001B[?1049h")
    assertThat(keepOut).doesNotContain("\u001B[?1049l")
    assertThat(keepOut).doesNotContain("\u001B[2J")
    assertThat(keepOut).doesNotContain("\u001B[H")
    assertThat(keepOut).doesNotContain("\u001B[?1000h")
    assertThat(keepOut).contains("\r\n\u001B[0m\u001B[?25h")

    val clearOut =
      runUntilText(
          encodeTextDocument("INLINE"),
          "INLINE",
          noProbeConfig(mode = TerminalSessionMode.Inline(rows = 4, clearOnExit = true)),
          size = TerminalSize(20, 10),
        )
        .writtenText()
    assertThat(clearOut).contains("\r\u001B[3A\u001B[J\u001B[0m\u001B[?25h")

    // Negative control: inline exit before any frame drawn emits neither \r\n nor rewind.
    val emptyBackend = TestTerminalBackend(initialSize = TerminalSize(20, 10)).apply { pushEof() }
    newSession(
        emptyBackend,
        noProbeConfig(mode = TerminalSessionMode.Inline(rows = 4, clearOnExit = true)),
      )
      .use { it.run() }
    assertThat(emptyBackend.writtenText()).doesNotContain("\u001B[3A")
    assertThat(emptyBackend.writtenText()).doesNotContain("\r\n")
  }

  @Test
  fun run_capabilityDrivenModes_enablesProtocolModesWithoutDoubleSyncWrap() = runBlocking {
    val fullCaps =
      TerminalCapabilities(
        ansiLevel = AnsiLevel.TRUECOLOR,
        synchronizedOutput = true,
        themeEvents = true,
        inBandResize = true,
        kittyKeyboard = true,
      )
    val fullOut =
      runUntilText(encodeTextDocument("SYNC"), "SYNC", noProbeConfig(capabilities = fullCaps))
        .writtenText()
    assertThat(fullOut).contains("\u001B[?2031h\u001B[?2048h\u001B[>1u")
    assertThat(fullOut).contains("\u001B[?2026h")
    assertThat(fullOut).contains("\u001B[?2026l")
    assertThat(fullOut).contains("\u001B[<u\u001B[?2048l\u001B[?2031l")

    // Negative control: unsupported capabilities emit none of 2031/2048/>1u/2026.
    val plainOut = runUntilText(encodeTextDocument("PLAIN"), "PLAIN").writtenText()
    assertThat(plainOut).doesNotContain("\u001B[?2026h")
    assertThat(plainOut).doesNotContain("\u001B[?2031h")
    assertThat(plainOut).doesNotContain("\u001B[?2048h")
    assertThat(plainOut).doesNotContain("\u001B[>1u")

    // Pre-wrapped emitter is not double-wrapped; empty diff emits zero 2026 markers.
    val preWrapped =
      object : TerminalFrameEmitter {
        override fun emitFull(frame: TerminalFrame): String = "\u001B[?2026hFRAME\u001B[?2026l"

        override fun emitDiff(previous: TerminalFrame?, current: TerminalFrame): String = ""
      }
    val wrappedOut =
      runUntilText(
          encodeTextDocument("A"),
          "FRAME",
          noProbeConfig(
            capabilities = fullCaps,
            rendererFactory = TerminalRendererFactory.fixed(StandardTerminalProfile(), preWrapped),
          ),
        )
        .writtenText()
    assertThat(wrappedOut).contains("\u001B[?2026hFRAME\u001B[?2026l")
    assertThat(wrappedOut).doesNotContain("\u001B[?2026h\u001B[?2026h")
  }

  @Test
  fun run_activeCapabilityProbe_updatesCapabilitiesAndThemeBeforeFrameZero() = runBlocking {
    val probeSessionRef = AtomicReference<TerminalSession>()
    val probeBackend =
      TestTerminalBackend(
        initialSize = TerminalSize(20, 4),
        env = mapOf("COLORTERM" to "truecolor"),
        autoResponder = { written ->
          if (written.toString(StandardCharsets.UTF_8).contains("\u001B[c")) {
            "\u001B[?2026;1\$y\u001B[?997;1n\u001B[?62;c".toByteArray(StandardCharsets.UTF_8)
          } else {
            null
          }
        },
        onWrite = { written ->
          if (written.toString(StandardCharsets.UTF_8).contains("\u001B[?1049h")) {
            probeSessionRef.get().requestExit()
          }
        },
      )
    val session =
      newSession(
        probeBackend,
        TerminalSessionConfig(
          capabilities = null,
          protocol = TerminalProtocolOptions(probeCapabilities = true, probeTimeoutMs = 50L),
        ),
      )
    probeSessionRef.set(session)
    session.use { it.run() }
    assertThat(session.currentCapabilities.synchronizedOutput).isTrue()
    assertThat(session.currentTheme).isEqualTo(TerminalTheme.DARK)
  }

  @Test
  fun run_defaultStandardRenderer_disablesExtendedUnderlinesMatchingStandardProfile() {
    val caps = TerminalCapabilities(ansiLevel = AnsiLevel.TRUECOLOR)
    val fullscreen = TerminalRendererFactory.STANDARD.create(caps, TerminalSessionMode.Fullscreen)
    val inline =
      TerminalRendererFactory.STANDARD.create(
        caps,
        TerminalSessionMode.Inline(rows = 5, originCol = 3),
      )

    assertThat(fullscreen.profile).isInstanceOf(StandardTerminalProfile::class.java)
    assertThat(fullscreen.profile.capabilities.extendedUnderlines).isFalse()
    val fsEmitter = fullscreen.emitter as StandardFrameEmitter
    assertThat(fsEmitter.extendedUnderlines).isFalse()
    assertThat(fsEmitter.inlineMode).isFalse()
    assertThat(fsEmitter.originCol).isEqualTo(0)

    val inEmitter = inline.emitter as StandardFrameEmitter
    assertThat(inEmitter.extendedUnderlines).isFalse()
    assertThat(inEmitter.inlineMode).isTrue()
    assertThat(inEmitter.originCol).isEqualTo(3)
  }

  @Test
  fun run_exceptionInCallbackOrCancellation_restoresTerminalModesAndRawMode() = runBlocking {
    val errBackend = TestTerminalBackend(initialSize = TerminalSize(20, 4)).apply { pushInput("x") }
    val errSession = newSession(errBackend, noProbeConfig(onKeyIntercept = { error("boom") }))
    val thrown = assertFailsWith<IllegalStateException> { errSession.run(encodeTextDocument("E")) }
    assertThat(thrown.message).isEqualTo("boom")
    assertThat(errBackend.isRawMode).isFalse()
    assertThat(errBackend.writtenText()).contains("\u001B[0m\u001B[?25h\u001B[?1049l")
    assertThat(errSession.isRunning).isFalse()
    errSession.close()

    val cancelBackend = TestTerminalBackend(initialSize = TerminalSize(20, 4))
    val started = CountDownLatch(1)
    cancelBackend.onWrite = { bytes ->
      if (bytes.toString(StandardCharsets.UTF_8).contains("WAIT")) started.countDown()
    }
    val cancelSession =
      TerminalSession(
        backend = cancelBackend,
        config = noProbeConfig(protocol = noProbeProtocol(idlePollTimeoutMs = 10L)),
        pollDispatcher = Dispatchers.Default,
      )
    val caughtCancellation = AtomicBoolean(false)
    val job =
      launch(Dispatchers.Default) {
        try {
          cancelSession.run(encodeTextDocument("WAIT"))
        } catch (ce: CancellationException) {
          caughtCancellation.set(true)
          throw ce
        }
      }
    assertThat(started.await(5, TimeUnit.SECONDS)).isTrue()
    job.cancelAndJoin()
    assertThat(caughtCancellation.get()).isTrue()
    assertThat(cancelBackend.isRawMode).isFalse()
    assertThat(cancelBackend.writtenText()).contains("\u001B[0m\u001B[?25h\u001B[?1049l")
    assertThat(cancelSession.isRunning).isFalse()
    cancelSession.close()
  }

  @Test
  fun run_staticAndAnimatedDocuments_idlesAtZeroRendersAndWakesOnExactTimer() = runBlocking {
    val staticBackend = SessionFakeClockBackend(initialSize = TerminalSize(20, 4))
    val staticFrames = AtomicInteger(0)
    val staticRef = AtomicReference<TerminalSession>()
    var idlePolls = 0
    staticBackend.onTimeoutAdvance = { if (++idlePolls >= 5) staticRef.get().requestExit() }
    val staticSession =
      newSession(
        backend = staticBackend,
        config =
          noProbeConfig(
            rendererFactory =
              TerminalRendererFactory.fixed(
                StandardTerminalProfile(),
                countingEmitter(staticFrames),
              ),
          ),
        clock = staticBackend.remoteClock,
        clockNanos = staticBackend::nowNanos,
      )
    staticRef.set(staticSession)
    staticSession.use { it.run(encodeTextDocument("STATIC")) }
    assertThat(staticFrames.get()).isEqualTo(1)
    assertThat(staticBackend.nowNanos).isEqualTo(250_000_000L)

    val animBackend = SessionFakeClockBackend(initialSize = TerminalSize(20, 4))
    val renderTimesMs = mutableListOf<Long>()
    val animRef = AtomicReference<TerminalSession>()
    val animEmitter =
      object : TerminalFrameEmitter {
        override fun emitFull(frame: TerminalFrame): String = record()

        override fun emitDiff(previous: TerminalFrame?, current: TerminalFrame): String = record()

        private fun record(): String {
          renderTimesMs.add(animBackend.nowNanos / 1_000_000L)
          if (renderTimesMs.size >= 3) animRef.get().requestExit()
          return "F${renderTimesMs.size}"
        }
      }
    val animSession =
      newSession(
        backend = animBackend,
        config =
          noProbeConfig(
            rendererFactory = TerminalRendererFactory.fixed(StandardTerminalProfile(), animEmitter),
          ),
        clock = animBackend.remoteClock,
        clockNanos = animBackend::nowNanos,
      )
    animRef.set(animSession)
    animSession.use { it.run(encodeWakeInDocument(wakeSeconds = 0.12f)) }
    assertThat(renderTimesMs).containsExactly(0L, 120L, 240L).inOrder()
  }

  @Test
  fun run_keyInterceptBeforePlayerDispatch_interceptsEscapeAndTracksIsTextInputActive() =
    runBlocking {
      val btnBackend = SessionFakeClockBackend(initialSize = TerminalSize(20, 8))
      btnBackend.enqueue('\t'.code, 0x1B)
      val interceptedKeys = mutableListOf<KeyCode>()
      val btnRef = AtomicReference<TerminalSession>()
      val btnSession =
        newSession(
          backend = btnBackend,
          config =
            noProbeConfig(
              protocol = noProbeProtocol(escapeTimeoutMs = 10L),
              onKeyIntercept = { key ->
                interceptedKeys.add(key.code)
                if (key.code == KeyCode.Escape) {
                  btnRef.get().requestExit()
                  true
                } else {
                  false
                }
              },
            ),
          clock = btnBackend.remoteClock,
          clockNanos = btnBackend::nowNanos,
        )
      btnRef.set(btnSession)
      btnSession.use { it.run(encodeButtonOnlyDocument(actionId = 1)) }
      assertThat(interceptedKeys).containsExactly(KeyCode.Tab, KeyCode.Escape).inOrder()

      val tiBackend = SessionFakeClockBackend(initialSize = TerminalSize(20, 8))
      tiBackend.enqueueText("\u001B[<0;3;2M\u001B[<0;3;2mq")
      tiBackend.enqueue(0x1B)
      tiBackend.enqueueTimeoutAndByte(20L, 0x1B)
      val statesObserved = mutableListOf<Pair<KeyCode, Boolean>>()
      val tiRef = AtomicReference<TerminalSession>()
      val tiSession =
        newSession(
          backend = tiBackend,
          config =
            noProbeConfig(
              protocol = noProbeProtocol(escapeTimeoutMs = 10L),
              onKeyIntercept = { key ->
                val active = tiRef.get().isTextInputActive
                statesObserved.add(key.code to active)
                if (!active && (key.code == KeyCode.Escape || key.code == KeyCode.Char('q'.code))) {
                  tiRef.get().requestExit()
                  true
                } else {
                  false
                }
              },
            ),
          clock = tiBackend.remoteClock,
          clockNanos = tiBackend::nowNanos,
        )
      tiRef.set(tiSession)
      assertThat(tiSession.isTextInputActive).isFalse()
      tiSession.use { it.run(encodeTextInputAndButtonDocument(singleLine = true, actionId = 2)) }
      assertThat(statesObserved)
        .containsExactly(
          KeyCode.Char('q'.code) to true,
          KeyCode.Escape to true,
          KeyCode.Escape to false,
        )
        .inOrder()
    }

  @Test
  fun run_ctrlCAndSigint_exitsByDefaultAndForwardsToInterceptorWhenDisabled() = runBlocking {
    val interceptorCalled = AtomicBoolean(false)
    val rawCtrlC =
      TestTerminalBackend(initialSize = TerminalSize(20, 4)).apply { pushInput(byteArrayOf(0x03)) }
    newSession(
        rawCtrlC,
        noProbeConfig(
          onKeyIntercept = {
            interceptorCalled.set(true)
            false
          },
        ),
      )
      .use { it.run(encodeTextDocument("A")) }
    assertThat(interceptorCalled.get()).isFalse()
    assertThat(rawCtrlC.isRawMode).isFalse()

    val kittyCtrlC =
      TestTerminalBackend(initialSize = TerminalSize(20, 4)).apply { pushInput("\u001B[99;5u") }
    newSession(kittyCtrlC, noProbeConfig()).use { it.run(encodeTextDocument("B")) }
    assertThat(kittyCtrlC.isRawMode).isFalse()

    val sigIntBackend = TestTerminalBackend(initialSize = TerminalSize(20, 4))
    val sigFired = AtomicBoolean(false)
    sigIntBackend.onWrite = { bytes ->
      if (
        bytes.toString(StandardCharsets.UTF_8).contains("SIG") &&
          sigFired.compareAndSet(false, true)
      ) {
        sigIntBackend.sendSignal(TerminalSignal.INT)
      }
    }
    newSession(sigIntBackend, noProbeConfig()).use { it.run(encodeTextDocument("SIG")) }
    assertThat(sigFired.get()).isTrue()
    assertThat(sigIntBackend.isRawMode).isFalse()

    // Negative control: exitOnInterrupt = false forwards Ctrl+C to onKeyIntercept.
    val disabledBackend =
      TestTerminalBackend(initialSize = TerminalSize(20, 4)).apply { pushInput(byteArrayOf(0x03)) }
    val forwardedCtrlC = AtomicBoolean(false)
    val disabledRef = AtomicReference<TerminalSession>()
    val disabledSession =
      newSession(
        disabledBackend,
        noProbeConfig(
          protocol = noProbeProtocol(exitOnInterrupt = false),
          onKeyIntercept = { key ->
            val isCtrlC =
              key.code == KeyCode.Char('c'.code) && key.modifiers == KeyModifiers(ctrl = true)
            if (isCtrlC) {
              forwardedCtrlC.set(true)
              disabledRef.get().requestExit()
            }
            isCtrlC
          },
        ),
      )
    disabledRef.set(disabledSession)
    disabledSession.use { it.run(encodeTextDocument("C")) }
    assertThat(forwardedCtrlC.get()).isTrue()
  }

  @Test
  fun run_eofOnInputStream_exitsCleanlyAndRestoresTerminal() = runBlocking {
    val backend = TestTerminalBackend(initialSize = TerminalSize(20, 4)).apply { pushEof() }
    newSession(backend, noProbeConfig(protocol = noProbeProtocol(exitOnInterrupt = false))).use {
      it.run(encodeTextDocument("EOF"))
    }
    assertThat(backend.isRawMode).isFalse()
    assertThat(backend.writtenText()).contains("\u001B[0m\u001B[?25h\u001B[?1049l")
  }

  @Test
  fun run_shutdownHookInvokedWhileActive_emitsVtExitSequenceOnceAndDoesNotDoubleEmitOnTeardown() =
    runBlocking {
      val registered = mutableListOf<Thread>()
      val unregistered = mutableListOf<Thread>()
      val registry =
        object : ShutdownHookRegistry {
          override fun register(hook: Thread) {
            registered.add(hook)
          }

          override fun unregister(hook: Thread): Boolean {
            unregistered.add(hook)
            return true
          }
        }
      val backend = TestTerminalBackend(initialSize = TerminalSize(20, 4))
      val session =
        TerminalSession(
          backend = backend,
          config = noProbeConfig(),
          clock = RemoteClock.SYSTEM,
          bitmapLoader = DefaultBitmapLoader,
          pollDispatcher = Dispatchers.IO,
          clockNanos = System::nanoTime,
          shutdownHookRegistry = registry,
        )
      var hookRan = false
      backend.onWrite = { bytes ->
        if (!hookRan && bytes.toString(StandardCharsets.UTF_8).contains("LIVE")) {
          hookRan = true
          // Simulate unclean JVM shutdown hook firing before teardownAfterRun completes.
          registered.single().run()
          session.requestExit()
        }
      }

      session.use { it.run(encodeTextDocument("LIVE")) }

      val out = backend.writtenText()
      val mouseOff = "\u001B[?1006l\u001B[?1002l\u001B[?1000l"
      val altScreenOff = "\u001B[0m\u001B[?25h\u001B[?1049l"
      assertThat(hookRan).isTrue()
      assertThat(registered).hasSize(1)
      assertThat(unregistered).containsExactly(registered.single())
      assertThat(out.windowed(mouseOff.length).count { it == mouseOff }).isEqualTo(1)
      assertThat(out.windowed(altScreenOff.length).count { it == altScreenOff }).isEqualTo(1)
    }

  @Test
  fun run_normalExit_unregistersVtShutdownHookWithoutLeaking() = runBlocking {
    val activeHooks = mutableSetOf<Thread>()
    val registry =
      object : ShutdownHookRegistry {
        override fun register(hook: Thread) {
          activeHooks.add(hook)
        }

        override fun unregister(hook: Thread): Boolean = activeHooks.remove(hook)
      }
    val backend = TestTerminalBackend(initialSize = TerminalSize(20, 4)).apply { pushEof() }
    val session =
      TerminalSession(
        backend = backend,
        config = noProbeConfig(protocol = noProbeProtocol(exitOnInterrupt = false)),
        clock = RemoteClock.SYSTEM,
        bitmapLoader = DefaultBitmapLoader,
        pollDispatcher = Dispatchers.IO,
        clockNanos = System::nanoTime,
        shutdownHookRegistry = registry,
      )

    session.use { it.run(encodeTextDocument("CLEAN")) }

    assertThat(activeHooks).isEmpty()
    assertThat(backend.writtenText()).contains("\u001B[?1006l\u001B[?1002l\u001B[?1000l")
    assertThat(backend.writtenText()).contains("\u001B[0m\u001B[?25h\u001B[?1049l")
  }

  @Test
  fun run_jlineBackendShutdownHookFiresWhileActive_writesVtExitSequenceBeforeBackendClose() =
    runBlocking {
      val hooks = mutableListOf<Thread>()
      val registry =
        object : ShutdownHookRegistry {
          override fun register(hook: Thread) {
            hooks.add(hook)
          }

          override fun unregister(hook: Thread): Boolean = hooks.remove(hook)
        }
      val pipedIn = PipedInputStream()
      val pipedOut = PipedOutputStream(pipedIn)
      val captured = ByteArrayOutputStream()
      val renderedLatch = CountDownLatch(1)
      val interceptOut =
        object : java.io.OutputStream() {
          override fun write(b: Int) {
            synchronized(captured) { captured.write(b) }
          }

          override fun write(b: ByteArray, off: Int, len: Int) {
            synchronized(captured) {
              captured.write(b, off, len)
              if (captured.toString(StandardCharsets.UTF_8).contains("JLINE")) {
                renderedLatch.countDown()
              }
            }
          }
        }
      val jlineTerminal =
        DumbTerminal("test", "xterm-256color", pipedIn, interceptOut, StandardCharsets.UTF_8)
      val backend =
        JLineTerminalBackend(
          terminal = jlineTerminal,
          defaultSize = TerminalSize(20, 4),
          envLookup = { null },
          shutdownHookRegistry = registry,
        )
      val session =
        TerminalSession(
          backend = backend,
          config = noProbeConfig(),
          clock = RemoteClock.SYSTEM,
          bitmapLoader = DefaultBitmapLoader,
          pollDispatcher = Dispatchers.IO,
          clockNanos = System::nanoTime,
          shutdownHookRegistry = registry,
        )

      val job = launch(Dispatchers.Default) { session.use { it.run(encodeTextDocument("JLINE")) } }
      assertThat(renderedLatch.await(5, TimeUnit.SECONDS)).isTrue()
      // Only JLineTerminalBackend's single coordinated shutdown hook is registered.
      assertThat(hooks).hasSize(1)

      hooks.single().run()
      pipedOut.close()
      job.join()

      val wire = synchronized(captured) { captured.toString(StandardCharsets.UTF_8) }
      assertThat(backend.isClosed).isTrue()
      assertThat(wire).contains("\u001B[?1006l\u001B[?1002l\u001B[?1000l")
      assertThat(wire).contains("\u001B[0m\u001B[?25h\u001B[?1049l")
    }

  @Test
  fun run_shutdownHookWriteThrowsUncheckedIo_swallowsWithoutPropagating() = runBlocking {
    val hooks = mutableListOf<Thread>()
    val registry =
      object : ShutdownHookRegistry {
        override fun register(hook: Thread) {
          hooks.add(hook)
        }

        override fun unregister(hook: Thread): Boolean = hooks.remove(hook)
      }
    val backend = TestTerminalBackend(initialSize = TerminalSize(20, 4))
    val session =
      TerminalSession(
        backend = backend,
        config = noProbeConfig(),
        clock = RemoteClock.SYSTEM,
        bitmapLoader = DefaultBitmapLoader,
        pollDispatcher = Dispatchers.IO,
        clockNanos = System::nanoTime,
        shutdownHookRegistry = registry,
      )
    var hookRan = false
    backend.onWrite = { bytes ->
      val text = bytes.toString(StandardCharsets.UTF_8)
      if (!hookRan && text.contains("ERR")) {
        hookRan = true
        backend.onWrite = { throw UncheckedIOException(IOException("broken pipe")) }
        hooks.single().run()
        backend.onWrite = null
        session.requestExit()
      }
    }

    session.use { it.run(encodeTextDocument("ERR")) }
    assertThat(hookRan).isTrue()
  }
}

class TerminalSessionMutationTest {

  @Test
  fun setDocument_fromHostActionCallback_swapsLiveAndPreservesPreviousOnMalformedBytes() =
    runBlocking {
      val backend =
        TestTerminalBackend(initialSize = TerminalSize(20, 8)).apply { pushInput("\t\r") }
      val sessionRef = AtomicReference<TerminalSession>()
      val swapped = AtomicBoolean(false)
      backend.onWrite = { bytes ->
        if (bytes.toString(StandardCharsets.UTF_8).contains("DOC_TWO")) {
          sessionRef.get().requestExit()
        }
      }
      val session =
        newSession(
          backend,
          noProbeConfig(
            onHostAction = { event ->
              if (event is HostActionEvent.IdAction && event.id == 42) {
                swapped.set(true)
                sessionRef.get().setDocument(encodeTextDocument("DOC_TWO"))
                assertFailsWith<IllegalArgumentException> {
                  sessionRef.get().setDocument(byteArrayOf(1, 2, 3))
                }
              }
            },
          ),
        )
      sessionRef.set(session)
      session.use { it.run(encodeButtonOnlyDocument(actionId = 42)) }

      assertThat(swapped.get()).isTrue()
      assertThat(backend.writtenText()).contains("DOC_TWO")
    }

  @Test
  fun swapProfile_liveDuringSession_reloadsDocPreservesOverridesAndUpdatesFps() = runBlocking {
    val backend = TestTerminalBackend(initialSize = TerminalSize(24, 4))
    val oldEmitterClosed = AtomicBoolean(false)
    val oldEmitter = CloseableStandardEmitter(onClose = { oldEmitterClosed.set(true) })
    val inlineGraphicsProfile = InlineGraphicsTestProfile()
    val swapped = AtomicBoolean(false)
    val sessionRef = AtomicReference<TerminalSession>()
    backend.onWrite = { bytes ->
      val text = bytes.toString(StandardCharsets.UTF_8)
      if (text.contains("OVERRIDE_VAL") && swapped.compareAndSet(false, true)) {
        sessionRef
          .get()
          .swapProfile(StandardTerminalProfile(), StandardFrameEmitter(extendedUnderlines = false))
      } else if (swapped.get() && text.contains(TerminalSessionVt.KITTY_CLEAR_GRAPHICS)) {
        sessionRef.get().requestExit()
      }
    }
    val session =
      newSession(
        backend,
        noProbeConfig(
          capabilities =
            TerminalCapabilities(ansiLevel = AnsiLevel.TRUECOLOR, kittyGraphics = true),
          rendererFactory = TerminalRendererFactory.fixed(inlineGraphicsProfile, oldEmitter),
        ),
      )
    sessionRef.set(session)
    session.setVariableOverride("label", "OVERRIDE_VAL")
    assertThat(session.currentTargetFps).isEqualTo(FrameScheduler.DEFAULT_KITTY_FPS)
    session.use { it.run(encodeNamedTextDocument(varName = "label", defaultText = "DEFAULT")) }

    assertThat(oldEmitterClosed.get()).isTrue()
    assertThat(session.currentProfile).isInstanceOf(StandardTerminalProfile::class.java)
    assertThat(session.currentTargetFps).isEqualTo(FrameScheduler.DEFAULT_STANDARD_FPS)
    assertThat(backend.writtenText()).contains(TerminalSessionVt.KITTY_CLEAR_GRAPHICS)
    assertThat(backend.writtenText()).contains("OVERRIDE_VAL")

    // Negative control: targetFpsOverride prevents swapProfile from changing FPS.
    val overrideBackend = TestTerminalBackend(initialSize = TerminalSize(20, 4))
    newSession(overrideBackend, noProbeConfig(targetFpsOverride = 24)).use {
      it.swapProfile(inlineGraphicsProfile, StandardFrameEmitter(extendedUnderlines = false))
      assertThat(it.currentTargetFps).isEqualTo(24)
    }
  }

  @Test
  fun setTheme_liveCallAndMode2031Event_updatesThemeAndRedraws() = runBlocking {
    val backend = TestTerminalBackend(initialSize = TerminalSize(20, 4))
    val frames = AtomicInteger(0)
    val sessionRef = AtomicReference<TerminalSession>()
    val emitter =
      object : TerminalFrameEmitter {
        override fun emitFull(frame: TerminalFrame): String = onRender()

        override fun emitDiff(previous: TerminalFrame?, current: TerminalFrame): String = onRender()

        private fun onRender(): String {
          val n = frames.incrementAndGet()
          if (n == 1) sessionRef.get().setTheme(TerminalTheme.DARK)
          else if (n == 2) backend.pushInput("\u001B[?997;2n")
          else if (n >= 3) sessionRef.get().requestExit()
          return "T$n"
        }
      }
    val session =
      newSession(
        backend,
        noProbeConfig(
          capabilities = TerminalCapabilities(ansiLevel = AnsiLevel.TRUECOLOR, themeEvents = true),
          rendererFactory = TerminalRendererFactory.fixed(StandardTerminalProfile(), emitter),
        ),
      )
    sessionRef.set(session)
    session.use { it.run(encodeTextDocument("THEME")) }

    assertThat(frames.get()).isEqualTo(3)
    assertThat(session.currentTheme).isEqualTo(TerminalTheme.LIGHT)
  }

  @Test
  fun setVariableOverride_beforeAndDuringSession_appliesClearsAndRejectsBlankName() = runBlocking {
    val backend = TestTerminalBackend(initialSize = TerminalSize(24, 4))
    val sessionRef = AtomicReference<TerminalSession>()
    val cleared = AtomicBoolean(false)
    backend.onWrite = { bytes ->
      val text = bytes.toString(StandardCharsets.UTF_8)
      if (text.contains("UPDATED") && cleared.compareAndSet(false, true)) {
        sessionRef.get().clearVariableOverride("label")
      } else if (cleared.get() && text.contains("INIT")) {
        sessionRef.get().requestExit()
      }
    }
    val session = newSession(backend, noProbeConfig())
    sessionRef.set(session)

    assertFailsWith<IllegalArgumentException> { session.setVariableOverride("  ", "bad") }
    assertFailsWith<IllegalArgumentException> { session.clearVariableOverride("") }
    session.setVariableOverride("label", "UPDATED")
    session.use { it.run(encodeNamedTextDocument(varName = "label", defaultText = "INIT")) }

    val out = backend.writtenText()
    assertThat(out).contains("UPDATED")
    assertThat(out.indexOf("INIT")).isGreaterThan(out.indexOf("UPDATED"))
  }

  @Test
  fun run_resizeFullscreenAndInline_updatesMetricsAndRewindsInline() = runBlocking {
    val fsBackend = TestTerminalBackend(initialSize = TerminalSize(80, 24))
    val fsRef = AtomicReference<TerminalSession>()
    val resizedSent = AtomicBoolean(false)
    fsBackend.onWrite = { bytes ->
      if (bytes.toString(StandardCharsets.UTF_8).contains("FS")) {
        if (resizedSent.compareAndSet(false, true))
          fsBackend.pushInput("\u001B[48;30;100;600;1000t")
        else if (fsRef.get().currentMetrics.columns == 100) fsRef.get().requestExit()
      }
    }
    val fsSession =
      newSession(
        fsBackend,
        noProbeConfig(
          capabilities = TerminalCapabilities(ansiLevel = AnsiLevel.TRUECOLOR, inBandResize = true),
        ),
      )
    fsRef.set(fsSession)
    fsSession.use { it.run(encodeTextDocument("FS")) }
    assertThat(fsSession.currentMetrics)
      .isEqualTo(TerminalMetrics(100, 30, cellPixelWidth = 10f, cellPixelHeight = 20f))

    val inlineCaps =
      TerminalCapabilities(
        ansiLevel = AnsiLevel.TRUECOLOR,
        windowPixelWidth = 800,
        windowPixelHeight = 480,
      )
    val inlineBackend = TestTerminalBackend(initialSize = TerminalSize(80, 24))
    val inlineRef = AtomicReference<TerminalSession>()
    val inlineResized = AtomicBoolean(false)
    inlineBackend.onWrite = { bytes ->
      val text = bytes.toString(StandardCharsets.UTF_8)
      if (text.contains("INL") && inlineResized.compareAndSet(false, true)) {
        inlineBackend.resize(60, 24, emitSignal = true)
      } else if (inlineResized.get() && text.contains("\r\u001B[3A\u001B[J")) {
        inlineRef.get().requestExit()
      }
    }
    val inlineSession =
      newSession(
        inlineBackend,
        noProbeConfig(
          mode = TerminalSessionMode.Inline(rows = 4, originCol = 2, clearOnExit = false),
          capabilities = inlineCaps,
        ),
      )
    inlineRef.set(inlineSession)
    assertThat(inlineSession.currentMetrics)
      .isEqualTo(TerminalMetrics(78, 4, cellPixelWidth = 10f, cellPixelHeight = 20f))
    inlineSession.use { it.run(encodeTextDocument("INL")) }
    assertThat(inlineSession.currentMetrics.columns).isEqualTo(58)
    assertThat(inlineSession.currentMetrics.rows).isEqualTo(4)
    assertThat(inlineBackend.writtenText()).contains("\r\u001B[3A\u001B[J")
  }

  @Test
  fun run_externalCoroutineMutations_updatesStateAndExitsCleanly() = runBlocking {
    val backend = TestTerminalBackend(initialSize = TerminalSize(24, 4))
    val firstDrawn = CountDownLatch(1)
    val updatedDrawn = CountDownLatch(1)
    backend.onWrite = { bytes ->
      val text = bytes.toString(StandardCharsets.UTF_8)
      if (text.contains("INITIAL")) firstDrawn.countDown()
      if (text.contains("EXT_VAL")) updatedDrawn.countDown()
    }
    val session =
      TerminalSession(
        backend = backend,
        config = noProbeConfig(protocol = noProbeProtocol(idlePollTimeoutMs = 10L)),
        pollDispatcher = Dispatchers.Default,
      )
    val runJob = launch(Dispatchers.Default) { session.run(encodeTextDocument("INITIAL")) }
    assertThat(firstDrawn.await(5, TimeUnit.SECONDS)).isTrue()

    session.setTheme(TerminalTheme.DARK)
    session.setVariableOverride("label", "EXT_VAL")
    session.setDocument(encodeNamedTextDocument(varName = "label", defaultText = "FALLBACK"))
    assertThat(updatedDrawn.await(5, TimeUnit.SECONDS)).isTrue()

    session.requestExit()
    runJob.join()
    session.close()
    assertThat(session.currentTheme).isEqualTo(TerminalTheme.DARK)
    assertThat(backend.isRawMode).isFalse()
    assertThat(backend.writtenText()).contains("EXT_VAL")
  }

  @Test
  fun run_concurrentRunOrClosedSession_throwsIllegalState(): Unit = runBlocking {
    val backend = TestTerminalBackend(initialSize = TerminalSize(20, 4))
    val emitterClosed = AtomicInteger(0)
    val emitter = CloseableStandardEmitter(onClose = { emitterClosed.incrementAndGet() })
    val started = CountDownLatch(1)
    backend.onWrite = { bytes ->
      if (bytes.toString(StandardCharsets.UTF_8).contains("RUN")) started.countDown()
    }
    val session =
      TerminalSession(
        backend = backend,
        config =
          noProbeConfig(
            rendererFactory = TerminalRendererFactory.fixed(StandardTerminalProfile(), emitter),
            protocol = noProbeProtocol(idlePollTimeoutMs = 10L),
          ),
        pollDispatcher = Dispatchers.Default,
      )
    val runJob = launch(Dispatchers.Default) { session.run(encodeTextDocument("RUN")) }
    assertThat(started.await(5, TimeUnit.SECONDS)).isTrue()
    assertFailsWith<IllegalStateException> { session.run() }

    session.requestExit()
    runJob.join()
    session.close()
    session.close()
    assertThat(emitterClosed.get()).isEqualTo(1)
    assertThat(backend.isClosed).isFalse()
    assertFailsWith<IllegalStateException> { session.run() }
    assertFailsWith<IllegalStateException> { session.setDocument(encodeTextDocument("X")) }
    assertFailsWith<IllegalStateException> {
      session.swapProfile(StandardTerminalProfile(), StandardFrameEmitter())
    }
    assertFailsWith<IllegalStateException> { session.setTheme(TerminalTheme.LIGHT) }
    assertFailsWith<IllegalStateException> { session.setVariableOverride("k", "v") }
    assertFailsWith<IllegalStateException> { session.clearVariableOverride("k") }
  }
}

class TerminalSessionHardeningTest {

  @Test
  fun close_concurrentWhileRunActive_exitsCleanlyWithoutRouterErrorOrDoubleClose() = runBlocking {
    repeat(10) {
      val backend = TestTerminalBackend(initialSize = TerminalSize(20, 4))
      val emitterClosed = AtomicInteger(0)
      val emitter = CloseableStandardEmitter(onClose = { emitterClosed.incrementAndGet() })
      val started = CountDownLatch(1)
      backend.onWrite = { bytes ->
        if (bytes.toString(StandardCharsets.UTF_8).contains("ACTIVE")) started.countDown()
      }
      val session =
        TerminalSession(
          backend = backend,
          config =
            noProbeConfig(
              rendererFactory = TerminalRendererFactory.fixed(StandardTerminalProfile(), emitter),
              protocol = noProbeProtocol(idlePollTimeoutMs = 1L),
            ),
          pollDispatcher = Dispatchers.IO,
        )
      val runJob = launch(Dispatchers.Default) { session.run(encodeTextDocument("ACTIVE")) }
      assertThat(started.await(5, TimeUnit.SECONDS)).isTrue()
      backend.pushInput("abc")
      session.close()
      runJob.join()
      session.close()

      assertThat(emitterClosed.get()).isEqualTo(1)
      assertThat(session.isRunning).isFalse()
      assertThat(backend.isRawMode).isFalse()
      assertThat(backend.isClosed).isFalse()
      assertThat(backend.writtenText()).contains("\u001B[?1049l")
    }
  }

  @Test
  fun close_concurrentDuringCapabilityProbe_closesEmittersOnceWithoutAltScreenEntry() =
    runBlocking {
      val probeStarted = CountDownLatch(1)
      val closeDone = CountDownLatch(1)
      val initCloseCount = AtomicInteger(0)
      val probedCloseCount = AtomicInteger(0)
      val createCount = AtomicInteger(0)
      val backend =
        BlockingProbeBackend(
          probeStarted = probeStarted,
          releaseProbe = closeDone,
          env = mapOf("TERM" to "xterm-256color"),
        )
      val session =
        TerminalSession(
          backend = backend,
          config =
            TerminalSessionConfig(
              capabilities = null,
              rendererFactory =
                TerminalRendererFactory { _, _ ->
                  val idx = createCount.getAndIncrement()
                  val counter = if (idx == 0) initCloseCount else probedCloseCount
                  TerminalRenderer(
                    StandardTerminalProfile(),
                    CloseableStandardEmitter(onClose = { counter.incrementAndGet() }),
                  )
                },
              protocol = TerminalProtocolOptions(probeCapabilities = true, probeTimeoutMs = 500L),
            ),
          pollDispatcher = Dispatchers.IO,
        )

      val runJob = launch(Dispatchers.Default) { session.run(encodeTextDocument("PROBE")) }
      assertThat(probeStarted.await(5, TimeUnit.SECONDS)).isTrue()
      session.close()
      closeDone.countDown()
      runJob.join()

      assertThat(initCloseCount.get()).isEqualTo(1)
      if (createCount.get() > 1) assertThat(probedCloseCount.get()).isEqualTo(1)
      assertThat(backend.writtenText()).doesNotContain("\u001B[?1049h")
      assertThat(backend.isRawMode).isFalse()
      assertThat(session.isRunning).isFalse()
    }

  @Test
  fun close_concurrentRenderAndKeyIntercept_blocksPostExitOutputAndActions() = runBlocking {
    val writeStarted = CountDownLatch(1)
    val closeDone = CountDownLatch(1)
    val emitterClosed = AtomicInteger(0)
    val frameEmitter =
      object : TerminalFrameEmitter, AutoCloseable {
        override fun emitFull(frame: TerminalFrame): String = "FRAME_PAYLOAD_XYZ"

        override fun emitDiff(previous: TerminalFrame?, current: TerminalFrame): String = ""

        override fun close() {
          emitterClosed.incrementAndGet()
        }
      }
    val renderBackend =
      TestTerminalBackend(initialSize = TerminalSize(20, 4)).apply {
        onWrite = { bytes ->
          if (bytes.toString(StandardCharsets.UTF_8).contains("FRAME_PAYLOAD_XYZ")) {
            writeStarted.countDown()
            closeDone.await(5, TimeUnit.SECONDS)
          }
        }
      }
    val renderSession =
      TerminalSession(
        backend = renderBackend,
        config =
          noProbeConfig(
            rendererFactory =
              TerminalRendererFactory.fixed(StandardTerminalProfile(), frameEmitter),
            protocol = noProbeProtocol(idlePollTimeoutMs = 5L),
          ),
        pollDispatcher = Dispatchers.IO,
      )
    val runJob = launch(Dispatchers.Default) { renderSession.run(encodeTextDocument("R")) }
    assertThat(writeStarted.await(5, TimeUnit.SECONDS)).isTrue()
    renderSession.close()
    closeDone.countDown()
    runJob.join()

    val out = renderBackend.writtenText()
    val exitIdx = out.indexOf("\u001B[?1049l")
    val frameIdx = out.indexOf("FRAME_PAYLOAD_XYZ")
    assertThat(exitIdx).isAtLeast(0)
    assertThat(frameIdx).isAtLeast(0)
    assertThat(frameIdx).isLessThan(exitIdx)
    assertThat(emitterClosed.get()).isEqualTo(1)
    assertThat(renderBackend.isRawMode).isFalse()

    // close() inside onKeyIntercept returning false must not dispatch or fire onHostAction.
    val interceptBackend =
      TestTerminalBackend(initialSize = TerminalSize(20, 8)).apply { pushInput("\t\r") }
    val hostActions = AtomicInteger(0)
    val interceptRef = AtomicReference<TerminalSession>()
    val interceptSession =
      newSession(
        interceptBackend,
        noProbeConfig(
          onHostAction = { hostActions.incrementAndGet() },
          onKeyIntercept = { key ->
            if (key.code == KeyCode.Enter) interceptRef.get().close()
            false
          },
        ),
      )
    interceptRef.set(interceptSession)
    interceptSession.run(encodeButtonOnlyDocument(actionId = 9))
    assertThat(hostActions.get()).isEqualTo(0)
    assertThat(interceptBackend.isRawMode).isFalse()
  }

  @Test
  fun run_overloadedContinuousAnimation_processesCtrlCWithoutInputStarvation() = runBlocking {
    val backend = SessionFakeClockBackend(initialSize = TerminalSize(20, 4))
    val frames = AtomicInteger(0)
    val slowEmitter =
      object : TerminalFrameEmitter {
        override fun emitFull(frame: TerminalFrame): String = renderSlow()

        override fun emitDiff(previous: TerminalFrame?, current: TerminalFrame): String =
          renderSlow()

        private fun renderSlow(): String {
          val n = frames.incrementAndGet()
          // Advance clock past the 10ms WakeIn deadline so waitMs == 0L on every iteration.
          backend.nowNanos += 20_000_000L
          if (n == 1) backend.enqueue(0x03)
          return "F$n"
        }
      }
    val session =
      newSession(
        backend = backend,
        config =
          noProbeConfig(
            rendererFactory = TerminalRendererFactory.fixed(StandardTerminalProfile(), slowEmitter),
          ),
        clock = backend.remoteClock,
        clockNanos = backend::nowNanos,
      )
    session.use { it.run(encodeWakeInDocument(wakeSeconds = 0.01f)) }

    assertThat(frames.get()).isAtMost(2)
    assertThat(backend.isRawMode).isFalse()
    assertThat(session.isRunning).isFalse()
  }

  @Test
  fun run_teardownFailureAndPartialEnter_preservesPrimaryExceptionAndRestoresModes() = runBlocking {
    // Primary callback error is preserved with teardown IOException attached as suppressed.
    val teardownFailBackend =
      FaultInjectingBackend(
        failWriteWhen = { it.contains("\u001B[?1049l") },
        writeError = IOException("broken-pipe-on-teardown"),
      )
    teardownFailBackend.delegate.pushInput("x")
    val errSession =
      newSession(
        teardownFailBackend,
        noProbeConfig(onKeyIntercept = { error("original-callback-error") }),
      )
    val thrown = assertFailsWith<IllegalStateException> { errSession.run(encodeTextDocument("E")) }
    assertThat(thrown.message).isEqualTo("original-callback-error")
    assertThat(thrown.suppressed).hasLength(1)
    assertThat(thrown.suppressed[0]).isInstanceOf(IOException::class.java)
    assertThat(thrown.suppressed[0].message).isEqualTo("broken-pipe-on-teardown")
    assertThat(teardownFailBackend.isRawMode).isFalse()
    assertThat(errSession.isRunning).isFalse()
    errSession.close()

    // Partial enterTerminalModes flush failure still attempts to restore alt-screen and raw mode.
    val flushCalls = AtomicInteger(0)
    val partialEnterBackend =
      FaultInjectingBackend(
        failFlushWhen = { flushCalls.incrementAndGet() == 1 },
        flushError = IOException("flush-failed"),
      )
    val partialSession = newSession(partialEnterBackend, noProbeConfig())
    val flushThrown = assertFailsWith<IOException> { partialSession.run(encodeTextDocument("P")) }
    assertThat(flushThrown.message).isEqualTo("flush-failed")
    assertThat(partialEnterBackend.delegate.writtenText()).contains("\u001B[?1049h")
    assertThat(partialEnterBackend.delegate.writtenText()).contains("\u001B[?1049l")
    assertThat(partialEnterBackend.isRawMode).isFalse()
    partialSession.close()

    // Clean EOF exit with broken pipe on teardown does not crash.
    val brokenPipeEof =
      FaultInjectingBackend(
        failWriteWhen = { it.contains("\u001B[?1049l") },
        writeError = IOException("broken-pipe"),
      )
    brokenPipeEof.delegate.pushEof()
    newSession(brokenPipeEof, noProbeConfig()).use { it.run(encodeTextDocument("EOF")) }
    assertThat(brokenPipeEof.isRawMode).isFalse()
  }

  @Test
  fun composeFrameWire_preWrappedSyncWithPrefixes_emitsSingleOuterSyncEnvelope() = runBlocking {
    val syncCaps =
      TerminalCapabilities(
        ansiLevel = AnsiLevel.TRUECOLOR,
        synchronizedOutput = true,
        kittyGraphics = true,
      )

    // 1. Pre-wrapped 2026 emitter + inline rewind produces single outer 2026 h/l pair.
    val inlineBackend = TestTerminalBackend(initialSize = TerminalSize(20, 10))
    val inlineFrames = AtomicInteger(0)
    val inlineRef = AtomicReference<TerminalSession>()
    val inlineSwapped = AtomicBoolean(false)
    inlineBackend.onWrite = { bytes ->
      val text = bytes.toString(StandardCharsets.UTF_8)
      if (text.contains("PRE1") && inlineSwapped.compareAndSet(false, true)) {
        inlineRef.get().setDocument(encodeTextDocument("TWO"))
      } else if (text.contains("PRE2")) {
        inlineRef.get().requestExit()
      }
    }
    val preWrappedInline =
      object : TerminalFrameEmitter {
        override fun emitFull(frame: TerminalFrame): String =
          "\u001B[?2026hPRE${inlineFrames.incrementAndGet()}\u001B[?2026l"

        override fun emitDiff(previous: TerminalFrame?, current: TerminalFrame): String = ""
      }
    val inlineSession =
      newSession(
        inlineBackend,
        noProbeConfig(
          mode = TerminalSessionMode.Inline(rows = 4, clearOnExit = true),
          capabilities = syncCaps,
          rendererFactory =
            TerminalRendererFactory.fixed(StandardTerminalProfile(), preWrappedInline),
        ),
      )
    inlineRef.set(inlineSession)
    inlineSession.use { it.run(encodeTextDocument("ONE")) }
    val inlineOut = inlineBackend.writtenText()
    assertThat(inlineOut).contains("\u001B[?2026h\r\u001B[3A\u001B[JPRE2\u001B[?2026l")
    assertThat(countOccurrences(inlineOut, TerminalSessionVt.SYNC_OUTPUT_BEGIN)).isEqualTo(2)
    assertThat(countOccurrences(inlineOut, TerminalSessionVt.SYNC_OUTPUT_END)).isEqualTo(2)

    // 2. Pre-wrapped 2026 emitter + Kitty graphics clear on swapProfile has zero nested 2026 h/l.
    val kittyBackend = TestTerminalBackend(initialSize = TerminalSize(20, 4))
    val kittyRef = AtomicReference<TerminalSession>()
    val swapped = AtomicBoolean(false)
    val preWrappedKitty =
      object : TerminalFrameEmitter {
        override fun emitFull(frame: TerminalFrame): String = "\u001B[?2026hKITTY\u001B[?2026l"

        override fun emitDiff(previous: TerminalFrame?, current: TerminalFrame): String = ""
      }
    kittyBackend.onWrite = { bytes ->
      val text = bytes.toString(StandardCharsets.UTF_8)
      if (text.contains("KITTY") && swapped.compareAndSet(false, true)) {
        kittyRef.get().swapProfile(StandardTerminalProfile(), preWrappedKitty)
      } else if (swapped.get() && text.contains(TerminalSessionVt.KITTY_CLEAR_GRAPHICS)) {
        kittyRef.get().requestExit()
      }
    }
    val kittySession =
      newSession(
        kittyBackend,
        noProbeConfig(
          capabilities = syncCaps,
          rendererFactory =
            TerminalRendererFactory.fixed(InlineGraphicsTestProfile(), preWrappedKitty),
        ),
      )
    kittyRef.set(kittySession)
    kittySession.use { it.run(encodeTextDocument("K")) }
    val kittyOut = kittyBackend.writtenText()
    assertThat(kittyOut)
      .contains("\u001B[?2026h${TerminalSessionVt.KITTY_CLEAR_GRAPHICS}KITTY\u001B[?2026l")
    assertThat(countOccurrences(kittyOut, TerminalSessionVt.SYNC_OUTPUT_BEGIN)).isEqualTo(2)
    assertThat(countOccurrences(kittyOut, TerminalSessionVt.SYNC_OUTPUT_END)).isEqualTo(2)
  }

  @Test
  fun run_inlineEmptyRedrawAndVerticalShrink_resetsDrawnRowsAndRewindsExactHeight() = runBlocking {
    // Empty full inline redraw after rewind resets inlineDrawnRows so exit emits no second rewind.
    val emptyRedrawBackend = TestTerminalBackend(initialSize = TerminalSize(20, 10))
    val emptyFrames = AtomicInteger(0)
    val emptyRef = AtomicReference<TerminalSession>()
    val swappedDoc = AtomicBoolean(false)
    emptyRedrawBackend.onWrite = { bytes ->
      val text = bytes.toString(StandardCharsets.UTF_8)
      if (text.contains("FIRST") && swappedDoc.compareAndSet(false, true)) {
        emptyRef.get().setDocument(encodeTextDocument("B"))
      } else if (swappedDoc.get() && text.contains("\r\u001B[3A\u001B[J")) {
        emptyRef.get().requestExit()
      }
    }
    val emptySecondEmitter =
      object : TerminalFrameEmitter {
        override fun emitFull(frame: TerminalFrame): String =
          if (emptyFrames.incrementAndGet() == 1) "FIRST" else ""

        override fun emitDiff(previous: TerminalFrame?, current: TerminalFrame): String = ""
      }
    val emptySession =
      newSession(
        emptyRedrawBackend,
        noProbeConfig(
          mode = TerminalSessionMode.Inline(rows = 4, clearOnExit = true),
          rendererFactory =
            TerminalRendererFactory.fixed(StandardTerminalProfile(), emptySecondEmitter),
        ),
      )
    emptyRef.set(emptySession)
    emptySession.use { it.run(encodeTextDocument("A")) }
    assertThat(countOccurrences(emptyRedrawBackend.writtenText(), "\r\u001B[3A\u001B[J"))
      .isEqualTo(1)

    // Inline vertical shrink (10 -> 2 rows) rewinds 4 rows on resize and 2 rows on exit.
    val shrinkBackend = TestTerminalBackend(initialSize = TerminalSize(20, 10))
    val shrinkRef = AtomicReference<TerminalSession>()
    val shrunk = AtomicBoolean(false)
    shrinkBackend.onWrite = { bytes ->
      val text = bytes.toString(StandardCharsets.UTF_8)
      if (text.contains("SH") && shrunk.compareAndSet(false, true)) {
        shrinkBackend.resize(20, 2, emitSignal = true)
      } else if (shrunk.get() && text.contains("\r\u001B[3A\u001B[J")) {
        shrinkRef.get().requestExit()
      }
    }
    val shrinkSession =
      newSession(
        shrinkBackend,
        noProbeConfig(mode = TerminalSessionMode.Inline(rows = 4, clearOnExit = true)),
      )
    shrinkRef.set(shrinkSession)
    shrinkSession.use { it.run(encodeTextDocument("SH")) }
    val shrinkOut = shrinkBackend.writtenText()
    assertThat(shrinkOut).contains("\r\u001B[3A\u001B[J")
    assertThat(shrinkOut).contains("\r\u001B[1A\u001B[J\u001B[0m\u001B[?25h")
  }

  @Test
  fun setTheme_explicitBeforeRunWithActiveProbe_preservesExplicitThemeOverProbedTheme() =
    runBlocking {
      val sessionRef = AtomicReference<TerminalSession>()
      val backend =
        TestTerminalBackend(
          initialSize = TerminalSize(20, 4),
          env = mapOf("COLORTERM" to "truecolor"),
          autoResponder = { written ->
            if (written.toString(StandardCharsets.UTF_8).contains("\u001B[c")) {
              "\u001B[?2026;1\$y\u001B[?997;1n\u001B[?62;c".toByteArray(StandardCharsets.UTF_8)
            } else {
              null
            }
          },
          onWrite = { written ->
            if (written.toString(StandardCharsets.UTF_8).contains("\u001B[?1049h")) {
              sessionRef.get().requestExit()
            }
          },
        )
      val session =
        newSession(
          backend,
          TerminalSessionConfig(
            capabilities = null,
            initialTheme = null,
            protocol = TerminalProtocolOptions(probeCapabilities = true, probeTimeoutMs = 50L),
          ),
        )
      sessionRef.set(session)
      session.setTheme(TerminalTheme.LIGHT)
      session.use { it.run() }

      assertThat(session.currentCapabilities.synchronizedOutput).isTrue()
      assertThat(session.currentTheme).isEqualTo(TerminalTheme.LIGHT)
    }

  @Test
  fun close_concurrentDuringFactoryWithSharedEmitter_closesSharedEmitterOnce() = runBlocking {
    val factoryEntered = CountDownLatch(1)
    val closeDone = CountDownLatch(1)
    val sharedCloseCount = AtomicInteger(0)
    val sharedEmitter = CloseableStandardEmitter(onClose = { sharedCloseCount.incrementAndGet() })
    val fixedFactory = TerminalRendererFactory.fixed(StandardTerminalProfile(), sharedEmitter)
    val createCount = AtomicInteger(0)
    val backend =
      TestTerminalBackend(
        initialSize = TerminalSize(20, 4),
        env = mapOf("TERM" to "xterm-256color"),
        autoResponder = { written ->
          if (written.toString(StandardCharsets.UTF_8).contains("\u001B[c")) {
            "\u001B[?62;c".toByteArray(StandardCharsets.UTF_8)
          } else {
            null
          }
        },
      )
    val session =
      TerminalSession(
        backend = backend,
        config =
          TerminalSessionConfig(
            capabilities = null,
            rendererFactory =
              TerminalRendererFactory { caps, mode ->
                if (createCount.getAndIncrement() == 1) {
                  factoryEntered.countDown()
                  closeDone.await(5, TimeUnit.SECONDS)
                }
                fixedFactory.create(caps, mode)
              },
            protocol = TerminalProtocolOptions(probeCapabilities = true, probeTimeoutMs = 500L),
          ),
        pollDispatcher = Dispatchers.IO,
      )

    val runJob = launch(Dispatchers.Default) { session.run(encodeTextDocument("SHARED")) }
    assertThat(factoryEntered.await(5, TimeUnit.SECONDS)).isTrue()
    session.close()
    closeDone.countDown()
    runJob.join()

    assertThat(createCount.get()).isEqualTo(2)
    assertThat(sharedCloseCount.get()).isEqualTo(1)
    assertThat(backend.writtenText()).doesNotContain("\u001B[?1049h")
    assertThat(backend.isRawMode).isFalse()
    assertThat(session.isRunning).isFalse()
  }

  @Test
  fun close_concurrentWithThemeChangedEvents_exitsCleanlyWithoutIllegalState() = runBlocking {
    val themeBurst = "\u001B[?997;1n\u001B[?997;2n".repeat(150)
    val themeCaps = TerminalCapabilities(ansiLevel = AnsiLevel.TRUECOLOR, themeEvents = true)
    repeat(20) {
      val backend = TestTerminalBackend(initialSize = TerminalSize(20, 4))
      val started = CountDownLatch(1)
      backend.onWrite = { bytes ->
        if (bytes.toString(StandardCharsets.UTF_8).contains("THEME_RACE")) started.countDown()
      }
      val session =
        TerminalSession(
          backend = backend,
          config =
            noProbeConfig(
              capabilities = themeCaps,
              protocol = noProbeProtocol(idlePollTimeoutMs = 1L),
            ),
          pollDispatcher = Dispatchers.IO,
        )
      val runJob = launch(Dispatchers.Default) { session.run(encodeTextDocument("THEME_RACE")) }
      assertThat(started.await(5, TimeUnit.SECONDS)).isTrue()
      backend.pushInput(themeBurst)
      session.close()
      runJob.join()

      assertThat(session.isRunning).isFalse()
      assertThat(backend.isRawMode).isFalse()
      assertFailsWith<IllegalStateException> { session.setTheme(TerminalTheme.DARK) }
    }
  }

  @Test
  fun run_concurrentBackendCloseDuringStartupProbe_exitsCleanlyWithoutIllegalState() = runBlocking {
    val probeWritten = CountDownLatch(1)
    val backend =
      TestTerminalBackend(
        initialSize = TerminalSize(20, 6),
        env = mapOf("TERM" to "xterm-256color"),
        onWrite = { bytes ->
          if (bytes.toString(StandardCharsets.UTF_8).contains("\u001B[c")) probeWritten.countDown()
        },
      )
    val session =
      TerminalSession(
        backend = backend,
        config =
          TerminalSessionConfig(
            capabilities = null,
            protocol = TerminalProtocolOptions(probeCapabilities = true, probeTimeoutMs = 500L),
          ),
        pollDispatcher = Dispatchers.IO,
      )

    val runJob = launch(Dispatchers.Default) { session.run(encodeTextDocument("STARTUP")) }
    assertThat(probeWritten.await(5, TimeUnit.SECONDS)).isTrue()
    backend.close()
    runJob.join()

    assertThat(backend.isClosed).isTrue()
    assertThat(session.isRunning).isFalse()
    session.close()

    // Negative control: backend already closed before run() starts still throws IllegalState.
    val preClosedBackend = TestTerminalBackend(initialSize = TerminalSize(20, 6))
    val preClosedSession = newSession(preClosedBackend, noProbeConfig())
    preClosedBackend.close()
    assertFailsWith<IllegalStateException> { preClosedSession.run(encodeTextDocument("PRE")) }
    preClosedSession.close()
  }

  @Test
  fun buildFrameWire_preWrappedEmptyInlineFrameAfterRewind_resetsInlineDrawnRows() = runBlocking {
    val syncCaps = TerminalCapabilities(ansiLevel = AnsiLevel.TRUECOLOR, synchronizedOutput = true)
    val backend = TestTerminalBackend(initialSize = TerminalSize(20, 10))
    val frames = AtomicInteger(0)
    val sessionRef = AtomicReference<TerminalSession>()
    val swapped = AtomicBoolean(false)
    backend.onWrite = { bytes ->
      val text = bytes.toString(StandardCharsets.UTF_8)
      if (text.contains("ROW_FRAME_1") && swapped.compareAndSet(false, true)) {
        sessionRef.get().setDocument(encodeTextDocument("B"))
      } else if (swapped.get() && text.contains("\r\u001B[3A\u001B[J")) {
        sessionRef.get().requestExit()
      }
    }
    val preWrappedEmptySecond =
      object : TerminalFrameEmitter {
        override fun emitFull(frame: TerminalFrame): String =
          if (frames.incrementAndGet() == 1) "\u001B[?2026hROW_FRAME_1\u001B[?2026l"
          else "\u001B[?2026h\u001B[?2026l"

        override fun emitDiff(previous: TerminalFrame?, current: TerminalFrame): String = ""
      }
    val session =
      newSession(
        backend,
        noProbeConfig(
          mode = TerminalSessionMode.Inline(rows = 4, clearOnExit = true),
          capabilities = syncCaps,
          rendererFactory =
            TerminalRendererFactory.fixed(StandardTerminalProfile(), preWrappedEmptySecond),
        ),
      )
    sessionRef.set(session)
    session.use { it.run(encodeTextDocument("A")) }
    assertThat(countOccurrences(backend.writtenText(), "\r\u001B[3A\u001B[J")).isEqualTo(1)

    // Negative control: pre-wrapped empty diff (without rewind) preserves drawn rows for exit.
    val diffBackend = TestTerminalBackend(initialSize = TerminalSize(20, 10))
    val diffRef = AtomicReference<TerminalSession>()
    val diffTriggered = AtomicBoolean(false)
    val diffCalls = AtomicInteger(0)
    diffBackend.onWrite = { bytes ->
      if (
        bytes.toString(StandardCharsets.UTF_8).contains("DIFF_BASE") &&
          diffTriggered.compareAndSet(false, true)
      ) {
        diffRef.get().setTheme(TerminalTheme.DARK)
      }
    }
    val preWrappedEmptyDiff =
      object : TerminalFrameEmitter {
        override fun emitFull(frame: TerminalFrame): String = "\u001B[?2026hDIFF_BASE\u001B[?2026l"

        override fun emitDiff(previous: TerminalFrame?, current: TerminalFrame): String {
          diffCalls.incrementAndGet()
          diffRef.get().requestExit()
          return "\u001B[?2026h\u001B[?2026l"
        }
      }
    val diffSession =
      newSession(
        diffBackend,
        noProbeConfig(
          mode = TerminalSessionMode.Inline(rows = 4, clearOnExit = true),
          capabilities = syncCaps,
          rendererFactory =
            TerminalRendererFactory.fixed(StandardTerminalProfile(), preWrappedEmptyDiff),
        ),
      )
    diffRef.set(diffSession)
    diffSession.use { it.run(encodeTextDocument("BASE")) }
    assertThat(diffCalls.get()).isEqualTo(1)
    assertThat(countOccurrences(diffBackend.writtenText(), "\r\u001B[3A\u001B[J")).isEqualTo(1)
  }
}

private fun countOccurrences(text: String, needle: String): Int {
  var count = 0
  var idx = text.indexOf(needle)
  while (idx >= 0) {
    count++
    idx = text.indexOf(needle, idx + needle.length)
  }
  return count
}

private class BlockingProbeBackend(
  private val probeStarted: CountDownLatch,
  private val releaseProbe: CountDownLatch,
  private val env: Map<String, String> = emptyMap(),
) : TerminalBackend {
  private val delegate = TestTerminalBackend(initialSize = TerminalSize(20, 4), env = env)
  private val blockedOnce = AtomicBoolean(false)

  override val isRawMode: Boolean
    get() = delegate.isRawMode

  override val isClosed: Boolean
    get() = delegate.isClosed

  fun writtenText(): String = delegate.writtenText()

  override fun size(): TerminalSize = delegate.size()

  override fun enterRawMode() = delegate.enterRawMode()

  override fun exitRawMode() = delegate.exitRawMode()

  override fun readByte(timeoutMs: Long): Int {
    if (blockedOnce.compareAndSet(false, true)) {
      probeStarted.countDown()
      releaseProbe.await(5, TimeUnit.SECONDS)
      return TerminalBackend.READ_TIMEOUT
    }
    return delegate.readByte(timeoutMs)
  }

  override fun write(bytes: ByteArray) = delegate.write(bytes)

  override fun flush() = delegate.flush()

  override fun onSignal(signal: TerminalSignal, handler: () -> Unit): AutoCloseable =
    delegate.onSignal(signal, handler)

  override fun getEnv(name: String): String? = delegate.getEnv(name)

  override fun close() = delegate.close()
}

private class FaultInjectingBackend(
  private val failWriteWhen: (String) -> Boolean = { false },
  private val writeError: Throwable = IOException("write-error"),
  private val failFlushWhen: () -> Boolean = { false },
  private val flushError: Throwable = IOException("flush-error"),
) : TerminalBackend {
  val delegate = TestTerminalBackend(initialSize = TerminalSize(20, 4))

  override val isRawMode: Boolean
    get() = delegate.isRawMode

  override val isClosed: Boolean
    get() = delegate.isClosed

  override fun size(): TerminalSize = delegate.size()

  override fun enterRawMode() = delegate.enterRawMode()

  override fun exitRawMode() = delegate.exitRawMode()

  override fun readByte(timeoutMs: Long): Int = delegate.readByte(timeoutMs)

  override fun write(bytes: ByteArray) {
    delegate.write(bytes)
    if (failWriteWhen(bytes.toString(StandardCharsets.UTF_8))) throw writeError
  }

  override fun flush() {
    if (failFlushWhen()) throw flushError
    delegate.flush()
  }

  override fun onSignal(signal: TerminalSignal, handler: () -> Unit): AutoCloseable =
    delegate.onSignal(signal, handler)

  override fun getEnv(name: String): String? = delegate.getEnv(name)

  override fun close() = delegate.close()
}

private suspend fun runUntilText(
  doc: ByteArray,
  marker: String,
  config: TerminalSessionConfig = noProbeConfig(),
  size: TerminalSize = TerminalSize(20, 4),
): TestTerminalBackend {
  val backend = TestTerminalBackend(initialSize = size)
  val ref = AtomicReference<TerminalSession>()
  val triggered = AtomicBoolean(false)
  backend.onWrite = { bytes ->
    if (
      bytes.toString(StandardCharsets.UTF_8).contains(marker) &&
        triggered.compareAndSet(false, true)
    ) {
      ref.get().requestExit()
    }
  }
  val session = newSession(backend, config)
  ref.set(session)
  session.use { it.run(doc) }
  return backend
}

private fun noProbeProtocol(
  exitOnInterrupt: Boolean = true,
  escapeTimeoutMs: Long = InputRouter.DEFAULT_ESCAPE_TIMEOUT_MS,
  idlePollTimeoutMs: Long = TerminalProtocolOptions.DEFAULT_IDLE_POLL_TIMEOUT_MS,
): TerminalProtocolOptions =
  TerminalProtocolOptions(
    probeCapabilities = false,
    exitOnInterrupt = exitOnInterrupt,
    escapeTimeoutMs = escapeTimeoutMs,
    idlePollTimeoutMs = idlePollTimeoutMs,
  )

private fun noProbeConfig(
  mode: TerminalSessionMode = TerminalSessionMode.Fullscreen,
  capabilities: TerminalCapabilities = TerminalCapabilities(ansiLevel = AnsiLevel.TRUECOLOR),
  rendererFactory: TerminalRendererFactory = TerminalRendererFactory.STANDARD,
  targetFpsOverride: Int? = null,
  protocol: TerminalProtocolOptions = noProbeProtocol(),
  onHostAction: (HostActionEvent) -> Unit = {},
  onKeyIntercept: (TerminalInputEvent.Key) -> Boolean = { false },
): TerminalSessionConfig =
  TerminalSessionConfig(
    mode = mode,
    rendererFactory = rendererFactory,
    capabilities = capabilities,
    targetFpsOverride = targetFpsOverride,
    protocol = protocol,
    onHostAction = onHostAction,
    onKeyIntercept = onKeyIntercept,
  )

private fun newSession(
  backend: TerminalBackend,
  config: TerminalSessionConfig,
  clock: RemoteClock = RemoteClock.SYSTEM,
  pollDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
  clockNanos: () -> Long = System::nanoTime,
): TerminalSession =
  TerminalSession(backend, config, clock, DefaultBitmapLoader, pollDispatcher, clockNanos)

private fun countingEmitter(counter: AtomicInteger): TerminalFrameEmitter =
  object : TerminalFrameEmitter {
    override fun emitFull(frame: TerminalFrame): String = "F${counter.incrementAndGet()}"

    override fun emitDiff(previous: TerminalFrame?, current: TerminalFrame): String =
      "D${counter.incrementAndGet()}"
  }

private class CloseableStandardEmitter(private val onClose: () -> Unit) :
  TerminalFrameEmitter, AutoCloseable {
  private val delegate = StandardFrameEmitter(extendedUnderlines = false)

  override fun emitFull(frame: TerminalFrame): String = delegate.emitFull(frame)

  override fun emitDiff(previous: TerminalFrame?, current: TerminalFrame): String =
    delegate.emitDiff(previous, current)

  override fun close() = onClose()
}

private class InlineGraphicsTestProfile : TerminalProfile {
  private val delegate = StandardTerminalProfile(ansiLevel = AnsiLevel.TRUECOLOR)
  override val id: String = "test-inline-graphics"
  override val capabilities: ProfileCapabilities =
    ProfileCapabilities(ansiLevel = AnsiLevel.TRUECOLOR, inlineGraphics = true)

  override fun opcodeSupport(opcode: Int): SupportLevel = delegate.opcodeSupport(opcode)

  override fun createPaintContext(
    context: androidx.compose.remote.core.RemoteContext,
    metrics: TerminalMetrics,
    surface: codes.ingram.rcli.core.surface.TerminalSurfaceWriter,
  ) = delegate.createPaintContext(context, metrics, surface)
}

private class SessionFakeClockBackend(initialSize: TerminalSize = TerminalSize.DEFAULT) :
  TerminalBackend {
  var currentSize: TerminalSize = initialSize
  var nowNanos: Long = 0L
  var onTimeoutAdvance: (() -> Unit)? = null

  private val queue = ArrayDeque<() -> Int>()
  private val output = ByteArrayOutputStream()
  private val signals = SignalRegistry()
  private var rawMode = false
  private var closed = false

  val remoteClock: RemoteClock =
    object : RemoteClock {
      override fun millis(): Long = nowNanos / 1_000_000L

      override fun nanoTime(): Long = nowNanos

      override fun getZoneId(): String = "UTC"

      override fun snapshot(millis: Long?): RemoteClock.TimeSnapshot {
        val targetMillis = millis ?: millis()
        val zdt = Instant.ofEpochMilli(targetMillis).atZone(ZoneOffset.UTC)
        return object : RemoteClock.TimeSnapshot {
          override fun getMillis(): Long = targetMillis

          override fun getYear(): Int = zdt.year

          override fun getMonth(): Int = zdt.monthValue

          override fun getDayOfMonth(): Int = zdt.dayOfMonth

          override fun getDayOfYear(): Int = zdt.dayOfYear

          override fun getHour(): Int = zdt.hour

          override fun getMinute(): Int = zdt.minute

          override fun getSecond(): Int = zdt.second

          override fun getMillisOfSecond(): Int = (targetMillis % 1000L).toInt()

          override fun getDayOfWeek(): Int = zdt.dayOfWeek.value

          override fun getOffsetSeconds(): Int = 0
        }
      }
    }

  override val isRawMode: Boolean
    get() = rawMode

  override val isClosed: Boolean
    get() = closed

  fun enqueue(vararg bytes: Int) {
    for (b in bytes) queue.addLast { b }
  }

  fun enqueueText(text: String) {
    for (b in text.toByteArray(StandardCharsets.UTF_8)) queue.addLast { b.toInt() and 0xFF }
  }

  fun enqueueTimeoutAndByte(advanceMs: Long, nextByte: Int) {
    queue.addLast {
      nowNanos += advanceMs * 1_000_000L
      TerminalBackend.READ_TIMEOUT
    }
    queue.addLast { nextByte }
  }

  override fun size(): TerminalSize = currentSize

  override fun enterRawMode() {
    rawMode = true
  }

  override fun exitRawMode() {
    rawMode = false
  }

  override fun readByte(timeoutMs: Long): Int {
    require(timeoutMs >= 1L)
    if (closed) return TerminalBackend.READ_EOF
    if (queue.isNotEmpty()) return queue.removeFirst().invoke()
    nowNanos += timeoutMs * 1_000_000L
    onTimeoutAdvance?.invoke()
    return TerminalBackend.READ_TIMEOUT
  }

  override fun write(bytes: ByteArray) {
    output.write(bytes)
  }

  override fun flush() = Unit

  override fun onSignal(signal: TerminalSignal, handler: () -> Unit): AutoCloseable {
    val token = signals.add(signal, handler)
    return AutoCloseable { signals.remove(signal, token) }
  }

  override fun getEnv(name: String): String? = null

  override fun close() {
    closed = true
    signals.clear()
  }
}

private fun encodeSessionDoc(build: (WireBuffer) -> Unit): ByteArray {
  val wb = WireBuffer()
  build(wb)
  return wb.buffer.copyOf(wb.size())
}

private fun writeSessionV8Header(wb: WireBuffer, width: Int, height: Int) {
  wb.start(Operations.HEADER)
  wb.writeInt(76283905)
  wb.writeInt(2)
  wb.writeInt(0)
  wb.writeInt(3)
  writeSessionIntProp(wb, Header.DOC_WIDTH, width)
  writeSessionIntProp(wb, Header.DOC_HEIGHT, height)
  writeSessionIntProp(
    wb,
    Header.DOC_PROFILES,
    RcProfiles.PROFILE_ANDROIDX or RcProfiles.PROFILE_EXPERIMENTAL,
  )
}

private fun writeSessionIntProp(wb: WireBuffer, key: Short, value: Int) {
  wb.writeShort(key.toInt())
  wb.writeShort(Int.SIZE_BYTES)
  wb.writeInt(value)
}

private fun encodeTextDocument(text: String): ByteArray = encodeSessionDoc { wb ->
  writeSessionV8Header(wb, width = 160, height = 64)
  TextData.apply(wb, 42, text)
  DrawText.apply(wb, 42, 0, -1, 0, 0, 0f, 24f, false)
}

private fun encodeNamedTextDocument(varName: String, defaultText: String): ByteArray =
  encodeSessionDoc { wb ->
    writeSessionV8Header(wb, width = 160, height = 64)
    NamedVariable.apply(wb, 42, NamedVariable.STRING_TYPE, varName)
    TextData.apply(wb, 42, defaultText)
    DrawText.apply(wb, 42, 0, -1, 0, 0, 0f, 24f, false)
  }

private fun encodeWakeInDocument(wakeSeconds: Float): ByteArray = encodeSessionDoc { wb ->
  writeSessionV8Header(wb, width = 160, height = 64)
  TextData.apply(wb, 42, "ANIM")
  DrawText.apply(wb, 42, 0, -1, 0, 0, 0f, 24f, false)
  WakeIn.apply(wb, wakeSeconds)
}

private fun encodeButtonOnlyDocument(actionId: Int): ByteArray = encodeSessionDoc { wb ->
  writeSessionV8Header(wb, width = 160, height = 128)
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
  encodeSessionDoc { wb ->
    writeSessionV8Header(wb, width = 160, height = 128)
    TextData.apply(wb, 42, "")
    RootLayoutComponent.apply(wb, 1)
    ColumnLayout.apply(wb, 2, -1, 0, 0, 0f)
    LayoutComponentContent.apply(wb, 3)

    val flags = if (singleLine) TextInputLayout.FLAG_SINGLE_LINE else 0
    TextInputLayout.apply(wb, 10, -1, 42, 0, 0, flags, 0, 0, 0, 0)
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
