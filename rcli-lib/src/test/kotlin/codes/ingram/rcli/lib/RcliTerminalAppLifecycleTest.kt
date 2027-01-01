package codes.ingram.rcli.lib

import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.core.context.DefaultBitmapLoader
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
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertFailsWith
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test

class RcliTerminalAppLifecycleTest {

  @Test
  fun swapProfile_stagedBeforeRunWithProbing_survivesCapabilityProbingAndClosesOnce() = runTimed {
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
        "\u001B[6;16;10t\u001B[?2026;1\$y\u001B[?997;1n\u001B[?62;c"
          .toByteArray(StandardCharsets.UTF_8)
      } else {
        null
      }
    }
    val stagedEmitter = TrackingEmitter(marker = "[STAGED_FIXED]")
    val stagedProfile = NamedProfile("staged-fixed", StandardTerminalProfile())
    val app =
      RcliTerminalApp(
        config =
          RcliTerminalAppConfig(
            protocol = TerminalProtocolOptions(probeCapabilities = true, probeTimeoutMs = 500L),
          ),
        backend = backend,
        clock = FakeTestClock(1_000L),
      )
    app.swapProfile(stagedProfile, stagedEmitter, targetFps = 45)
    backend.onWrite = { bytes ->
      if (bytes.toString(StandardCharsets.UTF_8).contains("[STAGED_FIXED]")) {
        app.stop()
      }
    }

    app.use { it.run(initialDocument = encodeGreetingDocument("StagedSwap")) }

    assertThat(probeTriggered).isTrue()
    assertThat(backend.writtenText()).contains("[STAGED_FIXED]")
    assertThat(app.currentProfile?.id).isEqualTo("staged-fixed")
    assertThat(stagedEmitter.emitFullCount.get()).isAtLeast(1)
    assertThat(stagedEmitter.closeCount.get()).isEqualTo(1)

    // Negative control: if backendFactory throws before TerminalSession owns the staged emitter,
    // the emitter is still closed exactly once and not double-closed by app.close().
    val failedEmitter = TrackingEmitter(marker = "[FAIL]")
    val failingApp =
      RcliTerminalApp(
        config = noProbeConfig(),
        providedBackend = null,
        backendFactory = { error("backend open failed") },
        clock = FakeTestClock(1_000L),
        bitmapLoader = DefaultBitmapLoader,
        pollDispatcher = Dispatchers.IO,
      )
    failingApp.swapProfile(stagedProfile, failedEmitter)
    assertFailsWith<IllegalStateException> { failingApp.run() }
    failingApp.close()
    assertThat(failedEmitter.closeCount.get()).isEqualTo(1)
  }

  @Test
  fun currentTheme_mode2031ThemeChangedAfterSetTheme_reflectsLiveThemeOnExit() = runTimed {
    val backend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    val caps = TerminalCapabilities(ansiLevel = AnsiLevel.TRUECOLOR, themeEvents = true)
    val app =
      RcliTerminalApp(
        config =
          RcliTerminalAppConfig(
            capabilities = caps,
            protocol = TerminalProtocolOptions(probeCapabilities = false),
          ),
        backend = backend,
        clock = FakeTestClock(1_000L),
      )
    app.setTheme(TerminalTheme.DARK)
    app.setDocument(encodeThemedTextDocument())

    val sentMode2031 = AtomicBoolean(false)
    backend.onWrite = { bytes ->
      val text = bytes.toString(StandardCharsets.UTF_8)
      if (!sentMode2031.get() && text.contains("DARK")) {
        sentMode2031.set(true)
        app.setTheme(TerminalTheme.DARK)
        // Mode 2031 notification: Light theme (CSI ? 997 ; 2 n).
        backend.pushInput("\u001B[?997;2n")
      } else if (sentMode2031.get() && text.contains("LIGHT")) {
        app.stop()
      }
    }

    app.run()

    assertThat(sentMode2031.get()).isTrue()
    assertThat(app.currentTheme).isEqualTo(TerminalTheme.LIGHT)

    // Negative control: staged pendingDocument was consumed and is NOT re-rendered on a 2nd run.
    val secondBackend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    val secondApp = RcliTerminalApp(config = noProbeConfig(), backend = secondBackend)
    secondApp.setDocument(encodeGreetingDocument("OnceOnly"))
    secondBackend.onWrite = { bytes ->
      if (bytes.toString(StandardCharsets.UTF_8).contains("OnceOnly")) {
        secondApp.stop()
      }
    }
    secondApp.run()
    assertThat(secondBackend.writtenText()).contains("OnceOnly")

    secondBackend.pushEof()
    secondBackend.onWrite = null
    val beforeSecondRun = secondBackend.writtenText().length
    secondApp.run()
    assertThat(secondBackend.writtenText().substring(beforeSecondRun)).doesNotContain("OnceOnly")
    secondApp.close()
    app.close()
  }

  @Test
  fun run_preCancelledAndMidSessionCancel_propagatesCancellationAndClosesOwnedBackend() = runTimed {
    // 1. Pre-cancelled coroutine: never invokes backendFactory and throws CancellationException.
    val factoryCalls = AtomicInteger(0)
    val preCancelApp =
      RcliTerminalApp(
        config = noProbeConfig(),
        providedBackend = null,
        backendFactory = {
          factoryCalls.incrementAndGet()
          TestTerminalBackend()
        },
        clock = FakeTestClock(1_000L),
        bitmapLoader = DefaultBitmapLoader,
        pollDispatcher = Dispatchers.IO,
      )
    val cancelledJob = Job().apply { cancel() }
    assertFailsWith<CancellationException> {
      withContext(cancelledJob) { preCancelApp.run(encodeGreetingDocument("Never")) }
    }
    assertThat(factoryCalls.get()).isEqualTo(0)
    assertThat(preCancelApp.isRunning).isFalse()
    preCancelApp.close()

    // 2. Mid-session cancellation: propagates CancellationException, restores TTY, closes owned.
    val midBackend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    val midApp =
      RcliTerminalApp(
        config = noProbeConfig(),
        providedBackend = null,
        backendFactory = { midBackend },
        clock = FakeTestClock(1_000L),
        bitmapLoader = DefaultBitmapLoader,
        pollDispatcher = Dispatchers.IO,
      )
    val renderedLatch = CountDownLatch(1)
    midBackend.onWrite = { bytes ->
      if (bytes.toString(StandardCharsets.UTF_8).contains("MidCancel")) {
        renderedLatch.countDown()
      }
    }
    val midCancelled = AtomicBoolean(false)
    val midJob =
      launch(Dispatchers.Default) {
        try {
          midApp.run(initialDocument = encodeGreetingDocument("MidCancel"))
        } catch (e: CancellationException) {
          midCancelled.set(true)
          throw e
        }
      }
    assertThat(renderedLatch.await(5, TimeUnit.SECONDS)).isTrue()
    midJob.cancelAndJoin()
    assertThat(midCancelled.get()).isTrue()
    assertThat(midBackend.isRawMode).isFalse()
    assertThat(midBackend.isClosed).isTrue()
    assertThat(midBackend.writtenText()).contains("\u001B[?1049l")
    midApp.close()
  }

  @Test
  fun run_synchronousCancelInKeyInterceptor_propagatesCancellationAndClosesOwnedBackend() =
    runTimed {
      val syncBackend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
      val syncApp =
        RcliTerminalApp(
          config = noProbeConfig(),
          providedBackend = null,
          backendFactory = { syncBackend },
          clock = FakeTestClock(1_000L),
          bitmapLoader = DefaultBitmapLoader,
          pollDispatcher = Dispatchers.IO,
        )
      val pushedKey = AtomicBoolean(false)
      syncBackend.onWrite = { bytes ->
        if (!pushedKey.get() && bytes.toString(StandardCharsets.UTF_8).contains("SyncCancel")) {
          pushedKey.set(true)
          syncBackend.pushInput("x")
        }
      }
      val syncCancelled = AtomicBoolean(false)
      lateinit var syncJob: Job
      syncJob =
        launch(Dispatchers.Default, start = CoroutineStart.LAZY) {
          try {
            syncApp.run(
              initialDocument = encodeGreetingDocument("SyncCancel"),
              onKeyIntercept = { key ->
                if (key.code == KeyCode.Char('x'.code)) {
                  syncJob.cancel()
                  true
                } else {
                  false
                }
              },
            )
          } catch (e: CancellationException) {
            syncCancelled.set(true)
            throw e
          }
        }
      syncJob.join()
      assertThat(syncCancelled.get()).isTrue()
      assertThat(syncBackend.isRawMode).isFalse()
      assertThat(syncBackend.isClosed).isTrue()
      assertThat(syncBackend.writtenText()).contains("\u001B[?1049l")
      syncApp.close()
    }

  @Test
  fun rendererFactory_targetFpsProviderFailureOrInvalidFps_closesEmitterAndRethrows() {
    val throwingEmitter = TrackingEmitter()
    val throwingFactory =
      RcliTerminalAppConfig.rendererFactory(
        emitterProvider = { _, _, _ -> throwingEmitter },
        targetFpsProvider = { _, _ -> error("fps lookup failed") },
      )
    assertFailsWith<IllegalStateException> {
      throwingFactory.create(TerminalCapabilities.DEFAULT, TerminalSessionMode.Fullscreen)
    }
    assertThat(throwingEmitter.closeCount.get()).isEqualTo(1)

    val invalidFpsEmitter = TrackingEmitter()
    val invalidFpsFactory =
      RcliTerminalAppConfig.rendererFactory(
        emitterProvider = { _, _, _ -> invalidFpsEmitter },
        targetFpsProvider = { _, _ -> 0 },
      )
    assertFailsWith<IllegalArgumentException> {
      invalidFpsFactory.create(TerminalCapabilities.DEFAULT, TerminalSessionMode.Fullscreen)
    }
    assertThat(invalidFpsEmitter.closeCount.get()).isEqualTo(1)

    // Negative control: valid FPS does NOT close the returned emitter.
    val validEmitter = TrackingEmitter()
    val validFactory =
      RcliTerminalAppConfig.rendererFactory(
        emitterProvider = { _, _, _ -> validEmitter },
        targetFpsProvider = { _, _ -> 30 },
      )
    val renderer = validFactory.create(TerminalCapabilities.DEFAULT, TerminalSessionMode.Fullscreen)
    assertThat(renderer.targetFps).isEqualTo(30)
    assertThat(validEmitter.closeCount.get()).isEqualTo(0)
  }

  @Test
  fun run_rendererFactoryThrowsDuringInit_closesOwnedBackendAndPreservesBorrowedBackend() =
    runTimed {
      val profileFailFactory =
        RcliTerminalAppConfig.rendererFactory(profileProvider = { error("profile failure") })
      val ownedProfileBackend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
      val ownedProfileApp =
        RcliTerminalApp(
          config =
            RcliTerminalAppConfig(
              rendererFactory = profileFailFactory,
              protocol = TerminalProtocolOptions(probeCapabilities = false),
            ),
          providedBackend = null,
          backendFactory = { ownedProfileBackend },
          clock = FakeTestClock(1_000L),
          bitmapLoader = DefaultBitmapLoader,
          pollDispatcher = Dispatchers.IO,
        )
      assertFailsWith<IllegalStateException> { ownedProfileApp.run() }
      assertThat(ownedProfileBackend.isClosed).isTrue()
      ownedProfileApp.close()

      val emitterFailFactory =
        RcliTerminalAppConfig.rendererFactory(emitterProvider = { _, _, _ -> error("emit fail") })
      val ownedEmitterBackend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
      val ownedEmitterApp =
        RcliTerminalApp(
          config =
            RcliTerminalAppConfig(
              rendererFactory = emitterFailFactory,
              protocol = TerminalProtocolOptions(probeCapabilities = false),
            ),
          providedBackend = null,
          backendFactory = { ownedEmitterBackend },
          clock = FakeTestClock(1_000L),
          bitmapLoader = DefaultBitmapLoader,
          pollDispatcher = Dispatchers.IO,
        )
      assertFailsWith<IllegalStateException> { ownedEmitterApp.run() }
      assertThat(ownedEmitterBackend.isClosed).isTrue()
      ownedEmitterApp.close()

      // Negative control: borrowed backend MUST remain open when rendererFactory throws.
      val borrowedBackend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
      val borrowedApp =
        RcliTerminalApp(
          config =
            RcliTerminalAppConfig(
              rendererFactory = profileFailFactory,
              protocol = TerminalProtocolOptions(probeCapabilities = false),
            ),
          backend = borrowedBackend,
          clock = FakeTestClock(1_000L),
        )
      assertFailsWith<IllegalStateException> { borrowedApp.run() }
      assertThat(borrowedBackend.isClosed).isFalse()
      borrowedApp.close()
    }

  @Test
  fun close_calledTwiceWithStagedEmitter_closesEmitterExactlyOnce() {
    val firstEmitter = TrackingEmitter(marker = "[E1]")
    val secondEmitter = TrackingEmitter(marker = "[E2]")
    val app = RcliTerminalApp(config = noProbeConfig(), backend = TestTerminalBackend())

    app.swapProfile(StandardTerminalProfile(), firstEmitter)
    app.swapProfile(StandardTerminalProfile(), secondEmitter)
    assertThat(firstEmitter.closeCount.get()).isEqualTo(1)
    assertThat(secondEmitter.closeCount.get()).isEqualTo(0)

    app.close()
    app.close()

    assertThat(app.isClosed).isTrue()
    assertThat(firstEmitter.closeCount.get()).isEqualTo(1)
    assertThat(secondEmitter.closeCount.get()).isEqualTo(1)
  }

  @Test
  fun run_escapeKeyInterceptedAndBlankClearVariableOverride_handlesBothCorrectly() = runTimed {
    val backend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    val app =
      RcliTerminalApp(
        config =
          RcliTerminalAppConfig(
            protocol = TerminalProtocolOptions(probeCapabilities = false, escapeTimeoutMs = 10L),
          ),
        backend = backend,
        clock = FakeTestClock(1_000L),
      )

    // Idle validation: blank name throws, non-blank name succeeds.
    assertFailsWith<IllegalArgumentException> { app.clearVariableOverride("   ") }
    app.clearVariableOverride("nonExistentKey")

    val sawEscape = AtomicBoolean(false)
    val pushedEscape = AtomicBoolean(false)
    backend.onWrite = { bytes ->
      if (!pushedEscape.get() && bytes.toString(StandardCharsets.UTF_8).contains("EscDoc")) {
        pushedEscape.set(true)
        backend.pushInput("\u001B")
      }
    }

    app.use {
      it.run(
        initialDocument = encodeGreetingDocument("EscDoc"),
        onKeyIntercept = { key ->
          if (key.code == KeyCode.Escape) {
            sawEscape.set(true)
            app.stop()
            true
          } else {
            false
          }
        },
      )
    }

    assertThat(sawEscape.get()).isTrue()
  }

  @Test
  fun run_mutationsDuringBackendFactory_drainedAndAppliedToLiveSession() = runTimed {
    val backend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    lateinit var app: RcliTerminalApp
    app =
      RcliTerminalApp(
        config = noProbeConfig(initialTheme = TerminalTheme.LIGHT),
        providedBackend = null,
        backendFactory = {
          app.setTheme(TerminalTheme.DARK)
          app.setVariableOverride("title", "LateVar777")
          backend
        },
        clock = FakeTestClock(1_000L),
        bitmapLoader = DefaultBitmapLoader,
        pollDispatcher = Dispatchers.IO,
      )
    backend.onWrite = { bytes ->
      if (bytes.toString(StandardCharsets.UTF_8).contains("LateVar777")) {
        app.stop()
      }
    }

    app.use { it.run(initialDocument = encodeGreetingDocument("Initial")) }

    assertThat(backend.writtenText()).contains("LateVar777")
    assertThat(app.currentTheme).isEqualTo(TerminalTheme.DARK)
  }

  @Test
  fun run_concurrentMutatorsDuringShutdown_avoidsClosedSessionErrorsAndEmitterLeaks() = runTimed {
    val docA = encodeGreetingDocument("RaceA")
    val docB = encodeGreetingDocument("RaceB")
    val profile = StandardTerminalProfile()
    val emitters = ConcurrentLinkedQueue<TrackingEmitter>()
    val errors = ConcurrentLinkedQueue<RuntimeException>()

    repeat(15) {
      val iterBackend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
      val iterApp = RcliTerminalApp(config = noProbeConfig(), backend = iterBackend)
      val iterDone = AtomicBoolean(false)
      val iterHammer =
        launch(Dispatchers.Default) {
          var k = 0
          while (!iterDone.get()) {
            try {
              when (k++ % 5) {
                0 -> iterApp.setDocument(if (k % 2 == 0) docA else docB)
                1 -> iterApp.setTheme(if (k % 2 == 0) TerminalTheme.DARK else TerminalTheme.LIGHT)
                2 -> iterApp.setVariableOverride("title", "V$k")
                3 -> iterApp.clearVariableOverride("title")
                4 -> {
                  val emitter = TrackingEmitter()
                  emitters.add(emitter)
                  iterApp.swapProfile(profile, emitter)
                }
              }
            } catch (e: RuntimeException) {
              errors.add(e)
            }
          }
        }
      iterBackend.onWrite = { bytes ->
        val text = bytes.toString(StandardCharsets.UTF_8)
        if (text.contains("Race") || text.contains("V")) {
          iterApp.stop()
        }
      }
      try {
        iterApp.run(initialDocument = docA)
      } finally {
        iterDone.set(true)
        iterHammer.join()
        iterApp.close()
      }
    }

    assertThat(errors).isEmpty()
    assertThat(emitters).isNotEmpty()
    for (emitter in emitters) {
      assertThat(emitter.closeCount.get()).isEqualTo(1)
    }
  }

  @Test
  fun run_stagedSwapProfileCapabilitiesThrows_skipsBackendFactoryAndClosesEmitterOnce() = runTimed {
    val delegate = StandardTerminalProfile()
    val throwingProfile =
      object : TerminalProfile by delegate {
        override val capabilities: ProfileCapabilities
          get() = error("capabilities lookup failed")
      }
    val stagedEmitter = TrackingEmitter(marker = "[THROW_CAPS]")
    val backendFactoryCalls = AtomicInteger(0)
    val ownedBackend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    val app =
      RcliTerminalApp(
        config = noProbeConfig(),
        providedBackend = null,
        backendFactory = {
          backendFactoryCalls.incrementAndGet()
          ownedBackend
        },
        clock = FakeTestClock(1_000L),
        bitmapLoader = DefaultBitmapLoader,
        pollDispatcher = Dispatchers.IO,
      )
    app.swapProfile(throwingProfile, stagedEmitter, targetFps = null)

    val thrown = assertFailsWith<IllegalStateException> { app.run() }

    assertThat(thrown).hasMessageThat().contains("capabilities lookup failed")
    assertThat(backendFactoryCalls.get()).isEqualTo(0)
    assertThat(app.isRunning).isFalse()
    assertThat(stagedEmitter.closeCount.get()).isEqualTo(1)

    app.close()
    assertThat(stagedEmitter.closeCount.get()).isEqualTo(1)
  }

  @Test
  fun run_lateSwapProfileOldEmitterCloseThrows_closesEachEmitterOnceAndPropagatesError() =
    runTimed {
      val initialProfile = NamedProfile("initial-profile", StandardTerminalProfile())
      val lateProfile = NamedProfile("late-profile", StandardTerminalProfile())
      val oldEmitterCloseCount = AtomicInteger(0)
      val throwingOldEmitter =
        object : TerminalFrameEmitter, AutoCloseable {
          override fun emitFull(frame: TerminalFrame): String = ""

          override fun emitDiff(previous: TerminalFrame?, current: TerminalFrame): String = ""

          override fun close() {
            oldEmitterCloseCount.incrementAndGet()
            throw IOException("E1 close boom")
          }
        }
      val lateEmitter = TrackingEmitter(marker = "[LATE]")
      val ownedBackend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
      lateinit var app: RcliTerminalApp
      app =
        RcliTerminalApp(
          config = noProbeConfig(),
          providedBackend = null,
          backendFactory = {
            app.swapProfile(lateProfile, lateEmitter, targetFps = 30)
            ownedBackend
          },
          clock = FakeTestClock(1_000L),
          bitmapLoader = DefaultBitmapLoader,
          pollDispatcher = Dispatchers.IO,
        )
      app.swapProfile(initialProfile, throwingOldEmitter, targetFps = 30)

      val thrown =
        assertFailsWith<IOException> {
          app.run(initialDocument = encodeGreetingDocument("LateSwapFail"))
        }

      assertThat(thrown).hasMessageThat().contains("E1 close boom")
      assertThat(oldEmitterCloseCount.get()).isEqualTo(1)
      assertThat(lateEmitter.closeCount.get()).isEqualTo(1)
      assertThat(ownedBackend.isClosed).isTrue()
      assertThat(app.isRunning).isFalse()

      app.close()
      assertThat(oldEmitterCloseCount.get()).isEqualTo(1)
      assertThat(lateEmitter.closeCount.get()).isEqualTo(1)
    }

  @Test
  fun run_lateSwapSameProfileThrowsBeforeInstall_closesBothEmittersOnce() = runTimed {
    val delegate = StandardTerminalProfile()
    val flakySameProfile =
      object : TerminalProfile by delegate {
        override val capabilities: ProfileCapabilities
          get() = error("capabilities failed during late swap")
      }
    val initialEmitter = TrackingEmitter(marker = "[INIT]")
    val lateEmitter = TrackingEmitter(marker = "[LATE_SAME_PROFILE]")
    val ownedBackend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    lateinit var app: RcliTerminalApp
    app =
      RcliTerminalApp(
        config = noProbeConfig(),
        providedBackend = null,
        backendFactory = {
          app.swapProfile(flakySameProfile, lateEmitter, targetFps = 60)
          ownedBackend
        },
        clock = FakeTestClock(1_000L),
        bitmapLoader = DefaultBitmapLoader,
        pollDispatcher = Dispatchers.IO,
      )
    app.swapProfile(flakySameProfile, initialEmitter, targetFps = 60)

    val thrown =
      assertFailsWith<IllegalStateException> {
        app.run(initialDocument = encodeGreetingDocument("LateSameProfileFail"))
      }

    assertThat(thrown).hasMessageThat().contains("capabilities failed during late swap")
    assertThat(initialEmitter.closeCount.get()).isEqualTo(1)
    assertThat(lateEmitter.closeCount.get()).isEqualTo(1)
    assertThat(ownedBackend.isClosed).isTrue()
    assertThat(app.isRunning).isFalse()

    app.close()
    assertThat(initialEmitter.closeCount.get()).isEqualTo(1)
    assertThat(lateEmitter.closeCount.get()).isEqualTo(1)
  }
}
