package codes.ingram.rcli.lib

import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.ansi.emit.StandardFrameEmitter
import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.ProfileCapabilities
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalFrameEmitter
import codes.ingram.rcli.tty.TerminalCapabilities
import codes.ingram.rcli.tty.TerminalProtocolOptions
import codes.ingram.rcli.tty.TerminalSessionMode
import codes.ingram.rcli.tty.TerminalSize
import codes.ingram.rcli.tty.TestTerminalBackend
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertFailsWith
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test

class RcliTerminalAppTest {

  @Test
  fun run_fullscreenLifecycleWithProbing_probesCapabilitiesRendersAndRestoresTerminal() = runTimed {
    val backend =
      TestTerminalBackend(
        initialSize = TerminalSize(40, 8),
        env = mapOf("COLORTERM" to "truecolor"),
      )
    var probeTriggered = false
    backend.autoResponder = { bytes ->
      val text = bytes.toString(StandardCharsets.UTF_8)
      if (!probeTriggered && text.contains("\u001B[c")) {
        probeTriggered = true
        // CSI 16 t (10x16 cell px), DECRQM 2026 supported, Dark theme (997;1), DA1 sentinel.
        "\u001B[6;16;10t\u001B[?2026;1\$y\u001B[?997;1n\u001B[?62;c"
          .toByteArray(StandardCharsets.UTF_8)
      } else {
        null
      }
    }
    val app =
      RcliTerminalApp(
        config =
          RcliTerminalAppConfig(
            mode = TerminalSessionMode.Fullscreen,
            protocol = TerminalProtocolOptions(probeCapabilities = true, probeTimeoutMs = 500L),
          ),
        backend = backend,
        clock = FakeTestClock(1_000L),
      )
    backend.onWrite = { bytes ->
      if (bytes.toString(StandardCharsets.UTF_8).contains("Hello")) {
        app.stop()
      }
    }

    app.use { it.run(initialDocument = encodeGreetingDocument("Hello")) }

    val output = backend.writtenText()
    assertThat(probeTriggered).isTrue()
    assertThat(app.currentCapabilities.ansiLevel).isEqualTo(AnsiLevel.TRUECOLOR)
    assertThat(app.currentCapabilities.synchronizedOutput).isTrue()
    assertThat(app.currentCapabilities.cellPixelWidth).isEqualTo(10)
    assertThat(app.currentCapabilities.cellPixelHeight).isEqualTo(16)
    assertThat(app.currentTheme).isEqualTo(TerminalTheme.DARK)
    assertThat(app.currentMetrics?.columns).isEqualTo(40)
    assertThat(app.currentMetrics?.rows).isEqualTo(8)

    val enterIdx = output.indexOf("\u001B[?1049h\u001B[2J\u001B[H\u001B[?25l")
    val contentIdx = output.indexOf("Hello")
    val restoreIdx = output.indexOf("\u001B[0m\u001B[?25h\u001B[?1049l")
    assertThat(enterIdx).isAtLeast(0)
    assertThat(contentIdx).isGreaterThan(enterIdx)
    assertThat(restoreIdx).isGreaterThan(contentIdx)
    assertThat(backend.isRawMode).isFalse()
    assertThat(backend.isClosed).isFalse()

    // Negative control: probeCapabilities = false sends no DA1 probe and keeps default caps.
    val noProbeBackend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    val noProbeApp =
      RcliTerminalApp(
        config =
          RcliTerminalAppConfig(
            protocol = TerminalProtocolOptions(probeCapabilities = false),
          ),
        backend = noProbeBackend,
        clock = FakeTestClock(1_000L),
      )
    noProbeBackend.onWrite = { bytes ->
      if (bytes.toString(StandardCharsets.UTF_8).contains("Hello")) {
        noProbeApp.stop()
      }
    }
    noProbeApp.use { it.run(initialDocument = encodeGreetingDocument("Hello")) }
    assertThat(noProbeBackend.writtenText()).doesNotContain("\u001B[c")
    assertThat(noProbeApp.currentCapabilities).isEqualTo(TerminalCapabilities.DEFAULT)
  }

  @Test
  fun run_inlineModeKeepAndClearOnExit_omitsAltScreenAndMatchesClearFlag() = runTimed {
    val keepBackend = TestTerminalBackend(initialSize = TerminalSize(40, 12))
    val keepApp =
      RcliTerminalApp(
        config =
          noProbeConfig(
            mode = TerminalSessionMode.Inline(rows = 4, originCol = 2, clearOnExit = false),
          ),
        backend = keepBackend,
        clock = FakeTestClock(1_000L),
      )
    keepBackend.onWrite = { bytes ->
      if (bytes.toString(StandardCharsets.UTF_8).contains("InlineDoc")) {
        keepApp.stop()
      }
    }
    keepApp.use { it.run(initialDocument = encodeGreetingDocument("InlineDoc")) }

    val keepOut = keepBackend.writtenText()
    assertThat(keepOut).contains("InlineDoc")
    assertThat(keepOut).doesNotContain("\u001B[?1049h")
    assertThat(keepOut).doesNotContain("\u001B[?1049l")
    assertThat(keepOut).doesNotContain("\u001B[?1000h")
    assertThat(keepOut).contains("\r\n\u001B[0m\u001B[?25h")
    assertThat(keepApp.currentMetrics?.columns).isEqualTo(38)
    assertThat(keepApp.currentMetrics?.rows).isEqualTo(4)

    // Negative control: clearOnExit = true rewinds and clears the inline viewport on exit.
    val clearBackend = TestTerminalBackend(initialSize = TerminalSize(40, 12))
    val clearApp =
      RcliTerminalApp(
        config =
          noProbeConfig(
            mode = TerminalSessionMode.Inline(rows = 4, clearOnExit = true),
          ),
        backend = clearBackend,
        clock = FakeTestClock(1_000L),
      )
    clearBackend.onWrite = { bytes ->
      if (bytes.toString(StandardCharsets.UTF_8).contains("ClearDoc")) {
        clearApp.stop()
      }
    }
    clearApp.use { it.run(initialDocument = encodeGreetingDocument("ClearDoc")) }
    assertThat(clearBackend.writtenText()).contains("\r\u001B[3A\u001B[J\u001B[0m\u001B[?25h")
  }

  @Test
  fun run_keyInterceptor_consumesHostKeysBeforePlayerAndForwardsWhenFalse() = runTimed {
    val backend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    val app =
      RcliTerminalApp(
        config = noProbeConfig(),
        backend = backend,
        clock = FakeTestClock(1_000L),
      )
    val receivedActions = mutableListOf<HostActionEvent>()
    val interceptedKeys = mutableListOf<KeyCode>()
    val writeCount = AtomicInteger(0)

    backend.onWrite = {
      // Write #1 is enterSeq; write #2 is the first rendered frame (layout now measured).
      if (writeCount.incrementAndGet() == 2) {
        // Send Tab + Enter (NOT intercepted -> reaches document & triggers HostAction).
        backend.pushInput("\t\r")
      }
    }

    app.use {
      it.run(
        initialDocument = encodeInteractiveActionsDocument(),
        onHostAction = { action ->
          receivedActions.add(action)
          if (action is HostActionEvent.NamedAction && action.name == "submitAction") {
            backend.pushInput("q")
          }
        },
        onKeyIntercept = { key ->
          interceptedKeys.add(key.code)
          if (key.code == KeyCode.Char('q'.code)) {
            app.stop()
            true
          } else {
            false
          }
        },
      )
    }

    // Negative control: Tab and Enter returned false from interceptor and reached the document.
    assertThat(interceptedKeys).containsAtLeast(KeyCode.Tab, KeyCode.Enter, KeyCode.Char('q'.code))
    assertThat(receivedActions.filterIsInstance<HostActionEvent.NamedAction>().map { it.name })
      .contains("submitAction")
  }

  @Test
  fun run_liveMutations_appliesSetDocumentThemeAndVariableOverrides() = runTimed {
    val backend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    val app =
      RcliTerminalApp(
        config = noProbeConfig(initialTheme = TerminalTheme.LIGHT),
        backend = backend,
        clock = FakeTestClock(1_000L),
      )

    // Stage pre-run variable override before run().
    app.setVariableOverride("title", "Alpha111")
    val stage = AtomicInteger(0)

    backend.onWrite = { bytes ->
      val text = bytes.toString(StandardCharsets.UTF_8)
      when (stage.get()) {
        0 ->
          if (text.contains("Alpha111")) {
            stage.set(1)
            app.setVariableOverride("title", "Bravo222")
          }
        1 ->
          if (text.contains("Bravo222")) {
            stage.set(2)
            app.clearVariableOverride("title")
          }
        2 ->
          if (text.contains("Delta333")) {
            stage.set(3)
            app.setDocument(encodeThemedTextDocument())
          }
        3 ->
          if (text.contains("LIGHT")) {
            stage.set(4)
            app.setTheme(TerminalTheme.DARK)
          }
        4 ->
          if (text.contains("DARK")) {
            stage.set(5)
            app.stop()
          }
      }
    }

    app.use { it.run(initialDocument = encodeGreetingDocument("Delta333")) }

    assertThat(stage.get()).isEqualTo(5)
    assertThat(app.currentTheme).isEqualTo(TerminalTheme.DARK)
    val output = backend.writtenText()
    assertThat(output).contains("Alpha111")
    assertThat(output).contains("Bravo222")
    assertThat(output).contains("Delta333")
    assertThat(output).contains("LIGHT")
    assertThat(output).contains("DARK")
  }

  @Test
  fun run_customRendererFactoryAndSwapProfile_supportsPluggableProfilesAndClosesOldEmitter() =
    runTimed {
      val backend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
      val firstEmitter = TrackingEmitter(marker = "[FIRST]")
      val secondEmitter = TrackingEmitter(marker = "[SECOND]")
      val kittyLikeCapabilities =
        TerminalCapabilities(
          ansiLevel = AnsiLevel.TRUECOLOR,
          synchronizedOutput = true,
          kittyGraphics = true,
        )
      val factoryCapsObserved = AtomicReference<TerminalCapabilities?>()
      val customProfile1 = NamedProfile("custom-standard", StandardTerminalProfile())
      val customProfile2 = NamedProfile("custom-kitty", StandardTerminalProfile())

      val rendererFactory =
        RcliTerminalAppConfig.rendererFactory(
          profileProvider = { caps ->
            factoryCapsObserved.set(caps)
            customProfile1
          },
          emitterProvider = { _, _, _ -> firstEmitter },
          targetFpsProvider = { _, _ -> 30 },
        )
      val app =
        RcliTerminalApp(
          config =
            RcliTerminalAppConfig(
              capabilities = kittyLikeCapabilities,
              rendererFactory = rendererFactory,
              protocol = TerminalProtocolOptions(probeCapabilities = false),
            ),
          backend = backend,
          clock = FakeTestClock(1_000L),
        )

      val swapped = AtomicBoolean(false)
      backend.onWrite = { bytes ->
        val text = bytes.toString(StandardCharsets.UTF_8)
        if (!swapped.get() && text.contains("[FIRST]") && text.contains("SwapDoc")) {
          swapped.set(true)
          app.swapProfile(customProfile2, secondEmitter, targetFps = 60)
        } else if (swapped.get() && text.contains("[SECOND]") && text.contains("SwapDoc")) {
          app.stop()
        }
      }

      app.use { it.run(initialDocument = encodeGreetingDocument("SwapDoc")) }

      assertThat(factoryCapsObserved.get()).isEqualTo(kittyLikeCapabilities)
      assertThat(app.currentProfile?.id).isEqualTo("custom-kitty")
      assertThat(firstEmitter.emitFullCount.get()).isAtLeast(1)
      assertThat(firstEmitter.closeCount.get()).isEqualTo(1)
      assertThat(secondEmitter.emitFullCount.get()).isAtLeast(1)
      assertThat(secondEmitter.closeCount.get()).isEqualTo(1)
    }

  @Test
  fun run_ownedBackendOwnership_closesOwnedBackendOnSuccessAndOnError() = runTimed {
    // Success path: internally created backend MUST be closed on exit.
    val ownedSuccessBackend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    lateinit var successApp: RcliTerminalApp
    successApp =
      RcliTerminalApp(
        config = noProbeConfig(),
        providedBackend = null,
        backendFactory = { ownedSuccessBackend },
        clock = FakeTestClock(1_000L),
        bitmapLoader = codes.ingram.rcli.core.context.DefaultBitmapLoader,
        pollDispatcher = Dispatchers.IO,
      )
    ownedSuccessBackend.onWrite = { bytes ->
      if (bytes.toString(StandardCharsets.UTF_8).contains("OwnedOk")) {
        successApp.stop()
      }
    }
    successApp.use { it.run(initialDocument = encodeGreetingDocument("OwnedOk")) }
    assertThat(ownedSuccessBackend.isClosed).isTrue()
    assertThat(ownedSuccessBackend.isRawMode).isFalse()

    // Error path: malformed initial document throws, but owned backend is still closed.
    val ownedErrorBackend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    val errorApp =
      RcliTerminalApp(
        config = noProbeConfig(),
        providedBackend = null,
        backendFactory = { ownedErrorBackend },
        clock = FakeTestClock(1_000L),
        bitmapLoader = codes.ingram.rcli.core.context.DefaultBitmapLoader,
        pollDispatcher = Dispatchers.IO,
      )
    assertFailsWith<IllegalArgumentException> {
      errorApp.use { it.run(initialDocument = byteArrayOf(0x01, 0x02, 0x03)) }
    }
    assertThat(ownedErrorBackend.isClosed).isTrue()

    // Negative control: caller-provided backend is NOT closed on error.
    val borrowedErrorBackend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    val borrowedApp =
      RcliTerminalApp(
        config = noProbeConfig(),
        backend = borrowedErrorBackend,
        clock = FakeTestClock(1_000L),
      )
    assertFailsWith<IllegalArgumentException> {
      borrowedApp.use { it.run(initialDocument = byteArrayOf(0x01, 0x02, 0x03)) }
    }
    assertThat(borrowedErrorBackend.isClosed).isFalse()
  }

  @Test
  fun run_ctrlCAndEofShutdown_exitsCleanlyAndRespectsExitOnInterruptFlag() = runTimed {
    // Ctrl+C (0x03) triggers clean shutdown by default.
    val ctrlCBackend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    ctrlCBackend.onWrite = { bytes ->
      if (bytes.toString(StandardCharsets.UTF_8).contains("CtrlCDoc")) {
        ctrlCBackend.pushInput(byteArrayOf(0x03))
      }
    }
    RcliTerminalApp(
        config = noProbeConfig(),
        backend = ctrlCBackend,
        clock = FakeTestClock(1_000L),
      )
      .use { it.run(initialDocument = encodeGreetingDocument("CtrlCDoc")) }
    assertThat(ctrlCBackend.isRawMode).isFalse()
    assertThat(ctrlCBackend.writtenText()).contains("\u001B[?1049l")

    // Negative control: exitOnInterrupt = false does NOT exit on 0x03; explicit stop() exits.
    val ignoreCtrlCBackend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    val ignoreApp =
      RcliTerminalApp(
        config =
          RcliTerminalAppConfig(
            protocol = TerminalProtocolOptions(probeCapabilities = false, exitOnInterrupt = false),
          ),
        backend = ignoreCtrlCBackend,
        clock = FakeTestClock(1_000L),
      )
    val sawCtrlCInInterceptor = AtomicBoolean(false)
    ignoreCtrlCBackend.onWrite = { bytes ->
      if (bytes.toString(StandardCharsets.UTF_8).contains("IgnoreCtrlC")) {
        ignoreCtrlCBackend.pushInput(byteArrayOf(0x03))
      }
    }
    ignoreApp.use {
      it.run(
        initialDocument = encodeGreetingDocument("IgnoreCtrlC"),
        onKeyIntercept = { key ->
          if (key.code == KeyCode.Char('c'.code) && key.modifiers.ctrl) {
            sawCtrlCInInterceptor.set(true)
            ignoreApp.stop()
            true
          } else {
            false
          }
        },
      )
    }
    assertThat(sawCtrlCInInterceptor.get()).isTrue()

    // EOF triggers clean shutdown.
    val eofBackend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    eofBackend.pushEof()
    RcliTerminalApp(
        config = noProbeConfig(),
        backend = eofBackend,
        clock = FakeTestClock(1_000L),
      )
      .use { it.run(initialDocument = encodeGreetingDocument("EofDoc")) }
    assertThat(eofBackend.isRawMode).isFalse()
  }

  @Test
  fun lifecycle_stopBeforeRunCloseAndReentrancy_enforceStateInvariants() = runTimed {
    // stop() before run() exits immediately without touching backend.
    val unusedBackend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    val stoppedApp = RcliTerminalApp(config = noProbeConfig(), backend = unusedBackend)
    stoppedApp.stop()
    stoppedApp.run(initialDocument = encodeGreetingDocument("NeverShown"))
    assertThat(unusedBackend.writtenText()).isEmpty()
    assertThat(unusedBackend.rawModeTransitions).isEqualTo(0)

    // close() releases staged AutoCloseable emitter and rejects subsequent run() and mutations.
    val stagedEmitter = TrackingEmitter(marker = "[STAGED]")
    val closedApp = RcliTerminalApp(config = noProbeConfig(), backend = unusedBackend)
    closedApp.swapProfile(StandardTerminalProfile(), stagedEmitter)
    closedApp.close()
    assertThat(closedApp.isClosed).isTrue()
    assertThat(stagedEmitter.closeCount.get()).isEqualTo(1)
    assertFailsWith<IllegalStateException> { closedApp.run() }
    assertFailsWith<IllegalStateException> { closedApp.setTheme(TerminalTheme.DARK) }

    // Concurrent re-entrant run() throws IllegalStateException.
    val liveBackend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    val liveApp = RcliTerminalApp(config = noProbeConfig(), backend = liveBackend)
    val startedLatch = CountDownLatch(1)
    liveBackend.onWrite = { bytes ->
      if (bytes.toString(StandardCharsets.UTF_8).contains("Running")) {
        startedLatch.countDown()
      }
    }
    val job =
      launch(Dispatchers.Default) {
        liveApp.run(initialDocument = encodeGreetingDocument("Running"))
      }
    assertThat(startedLatch.await(5, TimeUnit.SECONDS)).isTrue()
    assertThat(liveApp.isRunning).isTrue()
    assertFailsWith<IllegalStateException> { liveApp.run() }
    liveApp.stop()
    job.join()
    assertThat(liveApp.isRunning).isFalse()
  }

  @Test
  fun configAndValidation_invalidArguments_throwIllegalArgumentException() {
    assertFailsWith<IllegalArgumentException> { RcliTerminalAppConfig(targetFpsOverride = 0) }
    assertFailsWith<IllegalArgumentException> { RcliTerminalAppConfig(targetFpsOverride = 1001) }
    assertFailsWith<IllegalArgumentException> { RcliTerminalAppConfig(densityOverride = 0f) }
    assertFailsWith<IllegalArgumentException> { RcliTerminalAppConfig(densityOverride = Float.NaN) }
    assertFailsWith<IllegalArgumentException> {
      RcliTerminalAppConfig(densityOverride = Float.POSITIVE_INFINITY)
    }

    val app = RcliTerminalApp(config = noProbeConfig(), backend = TestTerminalBackend())
    assertFailsWith<IllegalArgumentException> { app.setVariableOverride("   ", "val") }
    assertFailsWith<IllegalArgumentException> { app.setVariableOverride("unsupported", Any()) }
    assertFailsWith<IllegalArgumentException> {
      app.swapProfile(StandardTerminalProfile(), TrackingEmitter(), targetFps = 0)
    }
    app.close()
  }

  @Test
  fun run_ownedBackend_suppressesSystemOutDuringSessionAndRestoresOnExit() = runTimed {
    val originalOut = System.out
    val captured = ByteArrayOutputStream()
    val testOut = PrintStream(captured, true, StandardCharsets.UTF_8)
    System.setOut(testOut)
    try {
      val ownedBackend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
      var sawUnsuppressedInFactory = false
      lateinit var app: RcliTerminalApp
      app =
        RcliTerminalApp(
          config = noProbeConfig(),
          providedBackend = null,
          backendFactory = {
            sawUnsuppressedInFactory = System.out === testOut
            ownedBackend
          },
          clock = FakeTestClock(1_000L),
          bitmapLoader = codes.ingram.rcli.core.context.DefaultBitmapLoader,
          pollDispatcher = Dispatchers.IO,
        )
      ownedBackend.onWrite = { bytes ->
        if (bytes.toString(StandardCharsets.UTF_8).contains("Hello")) {
          System.out.println("leaked-remote-core-log")
          app.stop()
        }
      }

      app.use { it.run(initialDocument = encodeGreetingDocument("Hello")) }

      assertThat(sawUnsuppressedInFactory).isTrue()
      assertThat(System.out).isSameInstanceAs(testOut)
      assertThat(captured.toString(StandardCharsets.UTF_8)).doesNotContain("leaked-remote-core-log")
      System.out.println("after-exit-log")
      assertThat(captured.toString(StandardCharsets.UTF_8)).contains("after-exit-log")
    } finally {
      System.setOut(originalOut)
    }
  }

  @Test
  fun run_borrowedBackend_doesNotRedirectSystemOut() = runTimed {
    val originalOut = System.out
    val captured = ByteArrayOutputStream()
    val testOut = PrintStream(captured, true, StandardCharsets.UTF_8)
    System.setOut(testOut)
    try {
      val borrowedBackend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
      val app =
        RcliTerminalApp(
          config = noProbeConfig(),
          backend = borrowedBackend,
          clock = FakeTestClock(1_000L),
        )
      borrowedBackend.onWrite = { bytes ->
        if (bytes.toString(StandardCharsets.UTF_8).contains("Hello")) {
          System.out.println("borrowed-backend-stdout")
          app.stop()
        }
      }

      app.use { it.run(initialDocument = encodeGreetingDocument("Hello")) }

      assertThat(System.out).isSameInstanceAs(testOut)
      assertThat(captured.toString(StandardCharsets.UTF_8)).contains("borrowed-backend-stdout")
    } finally {
      System.setOut(originalOut)
    }
  }

  @Test
  fun run_ownedBackendThrowsDuringSession_restoresSystemOut() = runTimed {
    val originalOut = System.out
    val captured = ByteArrayOutputStream()
    val testOut = PrintStream(captured, true, StandardCharsets.UTF_8)
    System.setOut(testOut)
    try {
      val ownedBackend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
      val app =
        RcliTerminalApp(
          config = noProbeConfig(),
          providedBackend = null,
          backendFactory = { ownedBackend },
          clock = FakeTestClock(1_000L),
          bitmapLoader = codes.ingram.rcli.core.context.DefaultBitmapLoader,
          pollDispatcher = Dispatchers.IO,
        )
      ownedBackend.onWrite = { bytes ->
        if (bytes.toString(StandardCharsets.UTF_8).contains("Hello")) {
          error("simulated session failure")
        }
      }

      assertFailsWith<IllegalStateException> {
        app.use { it.run(initialDocument = encodeGreetingDocument("Hello")) }
      }

      assertThat(System.out).isSameInstanceAs(testOut)
      System.out.println("restored-after-throw")
      assertThat(captured.toString(StandardCharsets.UTF_8)).contains("restored-after-throw")
    } finally {
      System.setOut(originalOut)
    }
  }
}

internal fun runTimed(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) = runBlocking {
  withTimeout(5_000L, block)
}

internal fun noProbeConfig(
  mode: TerminalSessionMode = TerminalSessionMode.Fullscreen,
  initialTheme: TerminalTheme? = null,
): RcliTerminalAppConfig =
  RcliTerminalAppConfig(
    mode = mode,
    initialTheme = initialTheme,
    protocol = TerminalProtocolOptions(probeCapabilities = false),
  )

internal class NamedProfile(
  override val id: String,
  private val delegate: TerminalProfile,
) : TerminalProfile by delegate {
  override val capabilities: ProfileCapabilities
    get() = delegate.capabilities
}

internal class TrackingEmitter(
  private val marker: String = "",
  private val delegate: TerminalFrameEmitter =
    StandardFrameEmitter(
      ansiLevel = AnsiLevel.TRUECOLOR,
      extendedUnderlines = false,
    ),
) : TerminalFrameEmitter, AutoCloseable {
  val emitFullCount = AtomicInteger(0)
  val closeCount = AtomicInteger(0)

  override fun emitFull(frame: TerminalFrame): String {
    emitFullCount.incrementAndGet()
    return marker + delegate.emitFull(frame)
  }

  override fun emitDiff(previous: TerminalFrame?, current: TerminalFrame): String =
    delegate.emitDiff(previous, current)

  override fun close() {
    closeCount.incrementAndGet()
  }
}
