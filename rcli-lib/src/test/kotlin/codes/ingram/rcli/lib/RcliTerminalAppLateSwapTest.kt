package codes.ingram.rcli.lib

import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.ansi.emit.StandardFrameEmitter
import codes.ingram.rcli.core.context.DefaultBitmapLoader
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalFrameEmitter
import codes.ingram.rcli.tty.TerminalProtocolOptions
import codes.ingram.rcli.tty.TerminalSize
import codes.ingram.rcli.tty.TestTerminalBackend
import com.google.common.truth.Truth.assertThat
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Test

class RcliTerminalAppLateSwapTest {

  @Test
  fun swapProfile_sameEmitterAfterLateSwap_keepsEmitterOpenUntilExit() = runTimed {
    val initialProfile = NamedProfile("initial-profile", StandardTerminalProfile())
    val lateProfile = NamedProfile("late-profile", StandardTerminalProfile())
    val reswapProfile = NamedProfile("reswap-profile", StandardTerminalProfile())
    val initialEmitter = TrackingEmitter(marker = "[INIT_E1]")
    val lateEmitter = TrackingEmitter(marker = "[LATE_E2]")
    val backend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    val closeCountAfterReswap = AtomicInteger(-1)
    val reswapped = AtomicBoolean(false)
    lateinit var app: RcliTerminalApp
    app =
      RcliTerminalApp(
        config = noProbeConfig(),
        providedBackend = null,
        backendFactory = {
          app.swapProfile(lateProfile, lateEmitter, targetFps = 30)
          backend
        },
        clock = FakeTestClock(1_000L),
        bitmapLoader = DefaultBitmapLoader,
        pollDispatcher = Dispatchers.IO,
      )
    app.swapProfile(initialProfile, initialEmitter, targetFps = 30)
    backend.onWrite = { bytes ->
      val text = bytes.toString(StandardCharsets.UTF_8)
      if (!reswapped.get() && text.contains("[LATE_E2]")) {
        reswapped.set(true)
        app.swapProfile(reswapProfile, lateEmitter, targetFps = 60)
        closeCountAfterReswap.set(lateEmitter.closeCount.get())
        app.stop()
      }
    }

    app.use { it.run(initialDocument = encodeGreetingDocument("ReswapSameEmitter")) }

    assertThat(reswapped.get()).isTrue()
    assertThat(closeCountAfterReswap.get()).isEqualTo(0)
    assertThat(app.currentProfile?.id).isEqualTo("reswap-profile")
    assertThat(initialEmitter.closeCount.get()).isEqualTo(1)
    assertThat(lateEmitter.closeCount.get()).isEqualTo(1)
  }

  @Test
  fun run_lateSwapThenProbeCompletes_preservesLateProfileAndKeepsEmitterOpen() = runTimed {
    val initialProfile = NamedProfile("initial-profile", StandardTerminalProfile())
    val lateProfile = NamedProfile("late-profile", StandardTerminalProfile())
    val probedProfile = NamedProfile("probed-profile", StandardTerminalProfile())
    val initialEmitter = TrackingEmitter(marker = "[INIT_E1]")
    val lateEmitter = TrackingEmitter(marker = "[LATE_PROBED]")
    val factoryCalls = AtomicInteger(0)
    val probeTriggered = AtomicBoolean(false)
    val closeCountWhileRunning = AtomicInteger(-1)
    val backend =
      TestTerminalBackend(
        initialSize = TerminalSize(40, 8),
        env = mapOf("COLORTERM" to "truecolor"),
      )
    backend.autoResponder = { bytes ->
      if (!probeTriggered.get() && bytes.toString(StandardCharsets.UTF_8).contains("\u001B[c")) {
        probeTriggered.set(true)
        "\u001B[6;16;10t\u001B[?2026;1\$y\u001B[?997;1n\u001B[?62;c"
          .toByteArray(StandardCharsets.UTF_8)
      } else {
        null
      }
    }
    lateinit var app: RcliTerminalApp
    app =
      RcliTerminalApp(
        config =
          RcliTerminalAppConfig(
            rendererFactory =
              RcliTerminalAppConfig.rendererFactory(
                profileProvider = {
                  if (factoryCalls.getAndIncrement() == 0) initialProfile else probedProfile
                },
                emitterProvider = { _, profile, _ ->
                  if (profile === initialProfile) initialEmitter else lateEmitter
                },
              ),
            protocol = TerminalProtocolOptions(probeCapabilities = true, probeTimeoutMs = 500L),
          ),
        providedBackend = null,
        backendFactory = {
          app.swapProfile(lateProfile, lateEmitter, targetFps = 30)
          backend
        },
        clock = FakeTestClock(1_000L),
        bitmapLoader = DefaultBitmapLoader,
        pollDispatcher = Dispatchers.IO,
      )
    backend.onWrite = { bytes ->
      if (bytes.toString(StandardCharsets.UTF_8).contains("[LATE_PROBED]")) {
        closeCountWhileRunning.compareAndSet(-1, lateEmitter.closeCount.get())
        app.stop()
      }
    }

    app.use { it.run(initialDocument = encodeGreetingDocument("ProbeSameEmitter")) }

    assertThat(probeTriggered.get()).isTrue()
    assertThat(factoryCalls.get()).isEqualTo(1)
    assertThat(closeCountWhileRunning.get()).isEqualTo(0)
    assertThat(app.currentProfile?.id).isEqualTo("late-profile")
    assertThat(initialEmitter.closeCount.get()).isEqualTo(1)
    assertThat(lateEmitter.closeCount.get()).isEqualTo(1)
  }

  @Test
  fun swapProfile_liveSwapDuringCapabilityProbe_preservesNewProfileAndAvoidsEmitAfterClose() =
    runTimed {
      val p1 = NamedProfile("p1", StandardTerminalProfile())
      val p2 = NamedProfile("p2", StandardTerminalProfile())
      val e1 = ProbeGuardEmitter(marker = "[E1]")
      val e2 = ProbeGuardEmitter(marker = "[E2]")
      val probeTriggered = AtomicBoolean(false)
      val closeCountWhileRunning = AtomicInteger(-1)
      val backend =
        TestTerminalBackend(
          initialSize = TerminalSize(40, 8),
          env = mapOf("COLORTERM" to "truecolor"),
        )
      lateinit var app: RcliTerminalApp
      backend.autoResponder = { bytes ->
        if (!probeTriggered.get() && bytes.toString(StandardCharsets.UTF_8).contains("\u001B[c")) {
          probeTriggered.set(true)
          app.swapProfile(p2, e2, targetFps = 60)
          "\u001B[6;16;10t\u001B[?2026;1\$y\u001B[?997;1n\u001B[?62;c"
            .toByteArray(StandardCharsets.UTF_8)
        } else {
          null
        }
      }
      app =
        RcliTerminalApp(
          config =
            RcliTerminalAppConfig(
              protocol = TerminalProtocolOptions(probeCapabilities = true, probeTimeoutMs = 500L),
            ),
          backend = backend,
          clock = FakeTestClock(1_000L),
        )
      app.swapProfile(p1, e1, targetFps = 30)
      backend.onWrite = { bytes ->
        if (bytes.toString(StandardCharsets.UTF_8).contains("[E2]")) {
          closeCountWhileRunning.compareAndSet(-1, e2.closeCount.get())
          app.stop()
        }
      }

      app.use { it.run(initialDocument = encodeGreetingDocument("LiveSwapDuringProbe")) }

      assertThat(probeTriggered.get()).isTrue()
      assertThat(closeCountWhileRunning.get()).isEqualTo(0)
      assertThat(app.currentProfile?.id).isEqualTo("p2")
      assertThat(e1.closeCount.get()).isEqualTo(1)
      assertThat(e1.emitAfterClose.get()).isEqualTo(0)
      assertThat(e2.closeCount.get()).isEqualTo(1)
      assertThat(e2.emitAfterClose.get()).isEqualTo(0)
    }

  @Test
  fun run_stagedSwapThenSameEmitterLateSwapWithProbing_preservesLateProfile() = runTimed {
    val p1 = NamedProfile("p1", StandardTerminalProfile())
    val p2 = NamedProfile("p2", StandardTerminalProfile())
    val e1 = ProbeGuardEmitter(marker = "[E1]")
    val probeTriggered = AtomicBoolean(false)
    val closeCountWhileRunning = AtomicInteger(-1)
    val backend =
      TestTerminalBackend(
        initialSize = TerminalSize(40, 8),
        env = mapOf("COLORTERM" to "truecolor"),
      )
    backend.autoResponder = { bytes ->
      if (!probeTriggered.get() && bytes.toString(StandardCharsets.UTF_8).contains("\u001B[c")) {
        probeTriggered.set(true)
        "\u001B[6;16;10t\u001B[?2026;1\$y\u001B[?997;1n\u001B[?62;c"
          .toByteArray(StandardCharsets.UTF_8)
      } else {
        null
      }
    }
    lateinit var app: RcliTerminalApp
    app =
      RcliTerminalApp(
        config =
          RcliTerminalAppConfig(
            protocol = TerminalProtocolOptions(probeCapabilities = true, probeTimeoutMs = 500L),
          ),
        providedBackend = null,
        backendFactory = {
          app.swapProfile(p2, e1, targetFps = 60)
          backend
        },
        clock = FakeTestClock(1_000L),
        bitmapLoader = DefaultBitmapLoader,
        pollDispatcher = Dispatchers.IO,
      )
    app.swapProfile(p1, e1, targetFps = 30)
    backend.onWrite = { bytes ->
      if (bytes.toString(StandardCharsets.UTF_8).contains("[E1]")) {
        closeCountWhileRunning.compareAndSet(-1, e1.closeCount.get())
        app.stop()
      }
    }

    app.use { it.run(initialDocument = encodeGreetingDocument("SameEmitterLateProbe")) }

    assertThat(probeTriggered.get()).isTrue()
    assertThat(closeCountWhileRunning.get()).isEqualTo(0)
    assertThat(app.currentProfile?.id).isEqualTo("p2")
    assertThat(e1.closeCount.get()).isEqualTo(1)
    assertThat(e1.emitAfterClose.get()).isEqualTo(0)
  }

  @Test
  fun swapProfile_sameEmitterThenReplacementDuringStartup_closesInitialOnce() = runTimed {
    val initialProfile = NamedProfile("p1", StandardTerminalProfile())
    val restagedProfile = NamedProfile("p2", StandardTerminalProfile())
    val replacementProfile = NamedProfile("p3", StandardTerminalProfile())
    val e1 = TrackingEmitter(marker = "[E1]")
    val e2 = TrackingEmitter(marker = "[E2]")
    val backend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    val closeCountAfterRestage = AtomicInteger(-1)
    val closeCountAfterReplace = AtomicInteger(-1)
    lateinit var app: RcliTerminalApp
    app =
      RcliTerminalApp(
        config = noProbeConfig(),
        providedBackend = null,
        backendFactory = {
          app.swapProfile(restagedProfile, e1, targetFps = 30)
          closeCountAfterRestage.set(e1.closeCount.get())
          app.swapProfile(replacementProfile, e2, targetFps = 60)
          closeCountAfterReplace.set(e1.closeCount.get())
          backend
        },
        clock = FakeTestClock(1_000L),
        bitmapLoader = DefaultBitmapLoader,
        pollDispatcher = Dispatchers.IO,
      )
    app.swapProfile(initialProfile, e1, targetFps = 30)
    backend.onWrite = { bytes ->
      if (bytes.toString(StandardCharsets.UTF_8).contains("[E2]")) app.stop()
    }

    app.use { it.run(initialDocument = encodeGreetingDocument("StartupReplace")) }

    assertThat(closeCountAfterRestage.get()).isEqualTo(0)
    assertThat(closeCountAfterReplace.get()).isEqualTo(0)
    assertThat(app.currentProfile?.id).isEqualTo("p3")
    assertThat(e1.closeCount.get()).isEqualTo(1)
    assertThat(e2.closeCount.get()).isEqualTo(1)
  }

  @Test
  fun close_sameEmitterRestagedDuringStartup_closesEmitterOnce() = runTimed {
    val initialProfile = NamedProfile("p1", StandardTerminalProfile())
    val restagedProfile = NamedProfile("p2", StandardTerminalProfile())
    val e1 = TrackingEmitter(marker = "[E1]")
    val backend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    val closeCountAfterClose = AtomicInteger(-1)
    lateinit var app: RcliTerminalApp
    app =
      RcliTerminalApp(
        config = noProbeConfig(),
        providedBackend = null,
        backendFactory = {
          app.swapProfile(restagedProfile, e1, targetFps = 30)
          app.close()
          closeCountAfterClose.set(e1.closeCount.get())
          backend
        },
        clock = FakeTestClock(1_000L),
        bitmapLoader = DefaultBitmapLoader,
        pollDispatcher = Dispatchers.IO,
      )
    app.swapProfile(initialProfile, e1, targetFps = 30)

    app.run(initialDocument = encodeGreetingDocument("StartupClose"))

    assertThat(app.isClosed).isTrue()
    assertThat(closeCountAfterClose.get()).isEqualTo(0)
    assertThat(e1.closeCount.get()).isEqualTo(1)
  }

  @Test
  fun run_sameEmitterRestagedDuringStartupNoReplacement_keepsOpenUntilExit() = runTimed {
    val initialProfile = NamedProfile("p1", StandardTerminalProfile())
    val restagedProfile = NamedProfile("p2", StandardTerminalProfile())
    val e1 = TrackingEmitter(marker = "[E1]")
    val backend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    val closeCountWhileRunning = AtomicInteger(-1)
    lateinit var app: RcliTerminalApp
    app =
      RcliTerminalApp(
        config = noProbeConfig(),
        providedBackend = null,
        backendFactory = {
          app.swapProfile(restagedProfile, e1, targetFps = 60)
          backend
        },
        clock = FakeTestClock(1_000L),
        bitmapLoader = DefaultBitmapLoader,
        pollDispatcher = Dispatchers.IO,
      )
    app.swapProfile(initialProfile, e1, targetFps = 30)
    backend.onWrite = { bytes ->
      if (bytes.toString(StandardCharsets.UTF_8).contains("[E1]")) {
        closeCountWhileRunning.compareAndSet(-1, e1.closeCount.get())
        app.stop()
      }
    }

    app.use { it.run(initialDocument = encodeGreetingDocument("StartupSameEmitter")) }

    assertThat(closeCountWhileRunning.get()).isEqualTo(0)
    assertThat(app.currentProfile?.id).isEqualTo("p2")
    assertThat(e1.closeCount.get()).isEqualTo(1)
  }

  @Test
  fun run_sameEmitterRestagedBeforeStartupFailure_closesEmitterOnceAfterClose() = runTimed {
    val initialProfile = NamedProfile("p1", StandardTerminalProfile())
    val restagedProfile = NamedProfile("p2", StandardTerminalProfile())
    val e1 = TrackingEmitter(marker = "[E1]")
    lateinit var app: RcliTerminalApp
    app =
      RcliTerminalApp(
        config = noProbeConfig(),
        providedBackend = null,
        backendFactory = {
          app.swapProfile(restagedProfile, e1, targetFps = 30)
          error("simulated startup failure")
        },
        clock = FakeTestClock(1_000L),
        bitmapLoader = DefaultBitmapLoader,
        pollDispatcher = Dispatchers.IO,
      )
    app.swapProfile(initialProfile, e1, targetFps = 30)

    val failure = runCatching {
      app.run(initialDocument = encodeGreetingDocument("StartupFail"))
    }
      .exceptionOrNull()

    assertThat(failure).isInstanceOf(IllegalStateException::class.java)
    assertThat(e1.closeCount.get()).isEqualTo(1)
    app.close()
    assertThat(e1.closeCount.get()).isEqualTo(1)
  }

  @Test
  fun swapProfile_sameEmitterConcurrentWithShutdown_closesEmitterOnce() = runTimed {
    val initialProfile = NamedProfile("init", StandardTerminalProfile())
    val lateProfile = NamedProfile("late", StandardTerminalProfile())
    val reswapProfile = NamedProfile("reswap", StandardTerminalProfile())
    repeat(15) {
      val initialEmitter = TrackingEmitter(marker = "[INIT]")
      val lateEmitter = TrackingEmitter(marker = "[LATE]")
      val backend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
      val triggered = AtomicBoolean(false)
      var reswapThread: Thread? = null
      lateinit var app: RcliTerminalApp
      app =
        RcliTerminalApp(
          config = noProbeConfig(),
          providedBackend = null,
          backendFactory = {
            app.swapProfile(lateProfile, lateEmitter, targetFps = 30)
            backend
          },
          clock = FakeTestClock(1_000L),
          bitmapLoader = DefaultBitmapLoader,
          pollDispatcher = Dispatchers.IO,
        )
      app.swapProfile(initialProfile, initialEmitter, targetFps = 30)
      backend.onWrite = { bytes ->
        if (
          bytes.toString(StandardCharsets.UTF_8).contains("[LATE]") &&
            triggered.compareAndSet(false, true)
        ) {
          val thread = Thread { app.swapProfile(reswapProfile, lateEmitter, targetFps = 60) }
          reswapThread = thread
          thread.start()
          app.stop()
        }
      }

      app.run(initialDocument = encodeGreetingDocument("ShutdownRace"))
      reswapThread?.join(2_000L)

      assertThat(initialEmitter.closeCount.get()).isEqualTo(1)
      assertThat(lateEmitter.closeCount.get()).isEqualTo(1)
    }
  }

  @Test
  fun swapProfile_oldEmitterCloseThrowsDuringProbe_preservesNewProfileAndAvoidsDoubleClose() =
    runTimed {
      val p1 = NamedProfile("p1", StandardTerminalProfile())
      val p2 = NamedProfile("p2", StandardTerminalProfile())
      val e1 =
        ProbeGuardEmitter(marker = "[E1]", onClose = { error("simulated old emitter close error") })
      val e2 = ProbeGuardEmitter(marker = "[E2]")
      val probeTriggered = AtomicBoolean(false)
      val closeCountWhileRunning = AtomicInteger(-1)
      var swapFailure: Throwable? = null
      val backend =
        TestTerminalBackend(
          initialSize = TerminalSize(40, 8),
          env = mapOf("COLORTERM" to "truecolor"),
        )
      lateinit var app: RcliTerminalApp
      backend.autoResponder = { bytes ->
        if (!probeTriggered.get() && bytes.toString(StandardCharsets.UTF_8).contains("\u001B[c")) {
          probeTriggered.set(true)
          swapFailure = runCatching { app.swapProfile(p2, e2, targetFps = 60) }.exceptionOrNull()
          "\u001B[6;16;10t\u001B[?2026;1\$y\u001B[?997;1n\u001B[?62;c"
            .toByteArray(StandardCharsets.UTF_8)
        } else {
          null
        }
      }
      app =
        RcliTerminalApp(
          config =
            RcliTerminalAppConfig(
              protocol = TerminalProtocolOptions(probeCapabilities = true, probeTimeoutMs = 500L),
            ),
          backend = backend,
          clock = FakeTestClock(1_000L),
        )
      app.swapProfile(p1, e1, targetFps = 30)
      backend.onWrite = { bytes ->
        if (bytes.toString(StandardCharsets.UTF_8).contains("[E2]")) {
          closeCountWhileRunning.compareAndSet(-1, e2.closeCount.get())
          app.stop()
        }
      }

      app.use { it.run(initialDocument = encodeGreetingDocument("OldCloseThrows")) }

      assertThat(probeTriggered.get()).isTrue()
      assertThat(swapFailure).isInstanceOf(IllegalStateException::class.java)
      assertThat(closeCountWhileRunning.get()).isEqualTo(0)
      assertThat(app.currentProfile?.id).isEqualTo("p2")
      assertThat(e1.closeCount.get()).isEqualTo(1)
      assertThat(e1.emitAfterClose.get()).isEqualTo(0)
      assertThat(e2.closeCount.get()).isEqualTo(1)
      assertThat(e2.emitAfterClose.get()).isEqualTo(0)
    }

  @Test
  fun swapProfile_concurrentSwapDuringOldEmitterCloseAndProbe_preservesWinningProfile() = runTimed {
    val p1 = NamedProfile("p1", StandardTerminalProfile())
    val p2 = NamedProfile("p2", StandardTerminalProfile())
    val p3 = NamedProfile("p3", StandardTerminalProfile())
    val e2 = ProbeGuardEmitter(marker = "[E2]")
    val e3 = ProbeGuardEmitter(marker = "[E3]")
    val probeTriggered = AtomicBoolean(false)
    val concurrentSwapCompleted = AtomicBoolean(false)
    val closeCountWhileRunning = AtomicInteger(-1)
    lateinit var app: RcliTerminalApp
    val e1 =
      ProbeGuardEmitter(
        marker = "[E1]",
        onClose = {
          val worker = Thread {
            app.swapProfile(p3, e3, targetFps = 60)
            concurrentSwapCompleted.set(true)
          }
          worker.start()
          worker.join(2_000L)
        },
      )
    val backend =
      TestTerminalBackend(
        initialSize = TerminalSize(40, 8),
        env = mapOf("COLORTERM" to "truecolor"),
      )
    backend.autoResponder = { bytes ->
      if (!probeTriggered.get() && bytes.toString(StandardCharsets.UTF_8).contains("\u001B[c")) {
        probeTriggered.set(true)
        app.swapProfile(p2, e2, targetFps = 45)
        "\u001B[6;16;10t\u001B[?2026;1\$y\u001B[?997;1n\u001B[?62;c"
          .toByteArray(StandardCharsets.UTF_8)
      } else {
        null
      }
    }
    app =
      RcliTerminalApp(
        config =
          RcliTerminalAppConfig(
            protocol = TerminalProtocolOptions(probeCapabilities = true, probeTimeoutMs = 500L),
          ),
        backend = backend,
        clock = FakeTestClock(1_000L),
      )
    app.swapProfile(p1, e1, targetFps = 30)
    backend.onWrite = { bytes ->
      if (bytes.toString(StandardCharsets.UTF_8).contains("[E3]")) {
        closeCountWhileRunning.compareAndSet(-1, e3.closeCount.get())
        app.stop()
      }
    }

    app.use { it.run(initialDocument = encodeGreetingDocument("ConcurrentCloseSwap")) }

    assertThat(probeTriggered.get()).isTrue()
    assertThat(concurrentSwapCompleted.get()).isTrue()
    assertThat(closeCountWhileRunning.get()).isEqualTo(0)
    assertThat(app.currentProfile?.id).isEqualTo("p3")
    assertThat(e1.closeCount.get()).isEqualTo(1)
    assertThat(e1.emitAfterClose.get()).isEqualTo(0)
    assertThat(e2.closeCount.get()).isEqualTo(1)
    assertThat(e2.emitAfterClose.get()).isEqualTo(0)
    assertThat(e3.closeCount.get()).isEqualTo(1)
    assertThat(e3.emitAfterClose.get()).isEqualTo(0)
  }

  private class ProbeGuardEmitter(
    private val marker: String,
    private val onClose: () -> Unit = {},
    private val delegate: TerminalFrameEmitter =
      StandardFrameEmitter(ansiLevel = AnsiLevel.TRUECOLOR, extendedUnderlines = false),
  ) : TerminalFrameEmitter, AutoCloseable {
    val closeCount = AtomicInteger(0)
    val emitAfterClose = AtomicInteger(0)

    override fun emitFull(frame: TerminalFrame): String {
      if (closeCount.get() > 0) emitAfterClose.incrementAndGet()
      return marker + delegate.emitFull(frame)
    }

    override fun emitDiff(previous: TerminalFrame?, current: TerminalFrame): String {
      if (closeCount.get() > 0) emitAfterClose.incrementAndGet()
      return delegate.emitDiff(previous, current)
    }

    override fun close() {
      closeCount.incrementAndGet()
      onClose()
    }
  }
}
