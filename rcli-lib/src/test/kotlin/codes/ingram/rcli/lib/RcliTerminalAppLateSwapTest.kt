package codes.ingram.rcli.lib

import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.core.context.DefaultBitmapLoader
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
  fun run_lateSwapThenProbeReturnsSameEmitter_keepsEmitterOpenUntilExit() = runTimed {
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
    assertThat(factoryCalls.get()).isEqualTo(2)
    assertThat(closeCountWhileRunning.get()).isEqualTo(0)
    assertThat(app.currentProfile?.id).isEqualTo("probed-profile")
    assertThat(initialEmitter.closeCount.get()).isEqualTo(1)
    assertThat(lateEmitter.closeCount.get()).isEqualTo(1)
  }
}
