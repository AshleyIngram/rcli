package codes.ingram.rcli.lib

import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.ansi.emit.StandardFrameEmitter
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.ProfileCapabilities
import codes.ingram.rcli.core.profile.SupportLevel
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalFrameEmitter
import codes.ingram.rcli.tty.TerminalBackend
import codes.ingram.rcli.tty.TerminalProtocolOptions
import codes.ingram.rcli.tty.TerminalRenderer
import codes.ingram.rcli.tty.TerminalRendererFactory
import codes.ingram.rcli.tty.TerminalSize
import codes.ingram.rcli.tty.TestTerminalBackend
import com.google.common.truth.Truth.assertThat
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.jupiter.api.Test

class RcliTerminalAppEmitterHandleTest {

  @Test
  fun swapProfile_concurrentSameEmitterDifferentProfilesDuringProbe_preservesWinningProfile() =
    runTimed {
      val base = StandardTerminalProfile()
      val p0 = NamedProfile("p0-init", base)
      val p1 = NamedProfile("p1-slow-10", base)
      val p2 = NamedProfile("p2-fast-60", base)
      val e0 = GuardedCloseableEmitter(marker = "[E0_INIT]")
      val eShared = GuardedCloseableEmitter(marker = "[E_SHARED_PROBE]")
      val probeTriggered = AtomicBoolean(false)
      val preProbeWinner = AtomicReference<String?>(null)
      val closeWhileRunning = AtomicInteger(-1)
      val backend =
        TestTerminalBackend(
          initialSize = TerminalSize(40, 8),
          env = mapOf("COLORTERM" to "truecolor"),
        )
      lateinit var app: RcliTerminalApp
      backend.autoResponder = { bytes ->
        if (!probeTriggered.get() && bytes.toString(StandardCharsets.UTF_8).contains("\u001B[c")) {
          probeTriggered.set(true)
          repeat(12) {
            val gate = CountDownLatch(1)
            val t1 = Thread {
              gate.await(2, TimeUnit.SECONDS)
              app.swapProfile(p1, eShared, targetFps = 10)
            }
            val t2 = Thread {
              gate.await(2, TimeUnit.SECONDS)
              app.swapProfile(p2, eShared, targetFps = 60)
            }
            t1.start()
            t2.start()
            gate.countDown()
            t1.join(2_000L)
            t2.join(2_000L)
          }
          preProbeWinner.set(app.currentProfile?.id)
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
              rendererFactory = TerminalRendererFactory { _, _ -> TerminalRenderer(p0, e0, 30) },
              protocol = TerminalProtocolOptions(probeCapabilities = true, probeTimeoutMs = 500L),
            ),
          backend = backend,
          clock = FakeTestClock(1_000L),
        )
      backend.onWrite = { bytes ->
        if (bytes.toString(StandardCharsets.UTF_8).contains("[E_SHARED_PROBE]")) {
          closeWhileRunning.compareAndSet(-1, eShared.closeCount.get())
          app.stop()
        }
      }

      app.use { it.run(initialDocument = encodeGreetingDocument("SameEmitterDuringProbe")) }

      assertThat(probeTriggered.get()).isTrue()
      assertThat(preProbeWinner.get()).isAnyOf("p1-slow-10", "p2-fast-60")
      assertThat(app.currentProfile?.id).isEqualTo(preProbeWinner.get())
      assertThat(closeWhileRunning.get()).isEqualTo(0)
      assertThat(e0.closeCount.get()).isEqualTo(1)
      assertThat(e0.emitAfterClose.get()).isEqualTo(0)
      assertThat(eShared.closeCount.get()).isEqualTo(1)
      assertThat(eShared.emitAfterClose.get()).isEqualTo(0)
    }

  @Test
  fun swapProfile_repeatedFailingFreshEmitters_doesNotRetainOrCloseEntries() = runTimed {
    val base = StandardTerminalProfile()
    val p0 = NamedProfile("p0-init", base)
    val failingProfile =
      object : TerminalProfile by base {
        override val id: String = "p-always-fails"

        override fun opcodeSupport(opcode: Int): SupportLevel = error("simulated load failure")
      }
    val e0 = GuardedCloseableEmitter(marker = "[E0_ACTIVE]")
    val failedEmitters = List(40) { GuardedCloseableEmitter(marker = "[FAIL_$it]") }
    val backend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    val ranFailures = AtomicBoolean(false)
    val mapSizeDuringRun = AtomicInteger(-1)
    lateinit var app: RcliTerminalApp
    app =
      RcliTerminalApp(
        config =
          RcliTerminalAppConfig(
            rendererFactory = TerminalRendererFactory { _, _ -> TerminalRenderer(p0, e0, 30) },
            protocol = TerminalProtocolOptions(probeCapabilities = false),
          ),
        backend = backend,
        clock = FakeTestClock(1_000L),
      )
    val managedField = RcliTerminalApp::class.java.getDeclaredField("managedEmitters")
    managedField.isAccessible = true
    backend.onWrite = { bytes ->
      if (
        bytes.toString(StandardCharsets.UTF_8).contains("[E0_ACTIVE]") &&
          ranFailures.compareAndSet(false, true)
      ) {
        for (emitter in failedEmitters) {
          val err = runCatching { app.swapProfile(failingProfile, emitter, targetFps = 60) }
          assertThat(err.exceptionOrNull()).isInstanceOf(IllegalStateException::class.java)
        }
        val managed = managedField.get(app) as Map<*, *>
        mapSizeDuringRun.set(managed.size)
        app.stop()
      }
    }

    app.use { it.run(initialDocument = encodeGreetingDocument("FailedSwapNoLeak")) }

    val managedAfterExit = managedField.get(app) as Map<*, *>
    assertThat(ranFailures.get()).isTrue()
    assertThat(mapSizeDuringRun.get()).isEqualTo(1)
    assertThat(managedAfterExit).isEmpty()
    assertThat(app.currentProfile?.id).isEqualTo("p0-init")
    assertThat(e0.closeCount.get()).isEqualTo(1)
    assertThat(e0.emitAfterClose.get()).isEqualTo(0)
    for (emitter in failedEmitters) {
      assertThat(emitter.closeCount.get()).isEqualTo(0)
      assertThat(emitter.emitAfterClose.get()).isEqualTo(0)
    }
  }

  @Test
  fun swapProfile_concurrentReplaceAndRepassSameEmitter_neverClosesWhileActive() = runTimed {
    val base = StandardTerminalProfile()
    val p0 = NamedProfile("p0-init", base)
    val e0 = GuardedCloseableEmitter(marker = "[E0_REUSED]")
    val replacements = List(4) { GuardedCloseableEmitter(marker = "[E_REPL_$it]") }
    val backend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    val started = AtomicBoolean(false)
    val closeCountsWhileActive = mutableListOf<Int>()
    lateinit var app: RcliTerminalApp
    app =
      RcliTerminalApp(
        config =
          RcliTerminalAppConfig(
            rendererFactory = TerminalRendererFactory { _, _ -> TerminalRenderer(p0, e0, 30) },
            protocol = TerminalProtocolOptions(probeCapabilities = false),
          ),
        backend = backend,
        clock = FakeTestClock(1_000L),
      )
    backend.onWrite = { bytes ->
      if (
        bytes.toString(StandardCharsets.UTF_8).contains("[E0_REUSED]") &&
          started.compareAndSet(false, true)
      ) {
        for ((index, replacement) in replacements.withIndex()) {
          val entered = CountDownLatch(1)
          val release = CountDownLatch(1)
          val delayedRepassProfile =
            object : TerminalProfile by base {
              override val id: String = "p-repass-$index"
              override val capabilities: ProfileCapabilities
                get() {
                  entered.countDown()
                  release.await(2, TimeUnit.SECONDS)
                  return base.capabilities
                }
            }
          val replaceProfile = NamedProfile("p-replace-$index", base)
          val repassThread = Thread {
            app.swapProfile(delayedRepassProfile, e0, targetFps = null)
          }
          repassThread.start()
          assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue()
          app.swapProfile(replaceProfile, replacement, targetFps = 60)
          release.countDown()
          repassThread.join(2_000L)
          closeCountsWhileActive.add(e0.closeCount.get())
          app.setDocument(encodeGreetingDocument("AfterRepass_$index"))
        }
        app.stop()
      }
    }

    app.use { it.run(initialDocument = encodeGreetingDocument("RepeatedReplaceAndRepass")) }

    assertThat(started.get()).isTrue()
    assertThat(closeCountsWhileActive).containsExactly(0, 0, 0, 0)
    assertThat(app.currentProfile?.id).isEqualTo("p-repass-3")
    assertThat(e0.closeCount.get()).isEqualTo(1)
    assertThat(e0.emitAfterClose.get()).isEqualTo(0)
    for (replacement in replacements) {
      assertThat(replacement.closeCount.get()).isEqualTo(1)
      assertThat(replacement.emitAfterClose.get()).isEqualTo(0)
    }
  }

  @Test
  fun swapProfile_concurrentWithApplyProbedCapabilities_neverEmitsAfterClose() = runTimed {
    val base = StandardTerminalProfile()
    val p0 = NamedProfile("p0-staged", base)
    val p1 = NamedProfile("p1-mid-probe", base)
    val e0 = GuardedCloseableEmitter(marker = "[E0_STAGED]")
    val e1 = GuardedCloseableEmitter(marker = "[E1_MID_PROBE]")
    val probeTriggered = AtomicBoolean(false)
    val pausedInApplyProbe = AtomicBoolean(false)
    val enteredApplyProbeSize = CountDownLatch(1)
    val resumeApplyProbeSize = CountDownLatch(1)
    val e0CloseAfterSwap = AtomicInteger(-1)
    val e0CloseDuringEmit = AtomicInteger(-1)
    val innerBackend =
      TestTerminalBackend(
        initialSize = TerminalSize(40, 8),
        env = mapOf("COLORTERM" to "truecolor"),
      )
    innerBackend.autoResponder = { bytes ->
      if (!probeTriggered.get() && bytes.toString(StandardCharsets.UTF_8).contains("\u001B[c")) {
        probeTriggered.set(true)
        "\u001B[6;16;10t\u001B[?2026;1\$y\u001B[?997;1n\u001B[?62;c"
          .toByteArray(StandardCharsets.UTF_8)
      } else {
        null
      }
    }
    val backend =
      object : TerminalBackend by innerBackend {
        override fun size(): TerminalSize {
          if (probeTriggered.get() && pausedInApplyProbe.compareAndSet(false, true)) {
            enteredApplyProbeSize.countDown()
            resumeApplyProbeSize.await(2, TimeUnit.SECONDS)
          }
          return innerBackend.size()
        }
      }
    lateinit var app: RcliTerminalApp
    app =
      RcliTerminalApp(
        config =
          RcliTerminalAppConfig(
            capabilities = null,
            protocol = TerminalProtocolOptions(probeCapabilities = true, probeTimeoutMs = 500L),
          ),
        backend = backend,
        clock = FakeTestClock(1_000L),
      )
    app.swapProfile(p0, e0, targetFps = 30)
    innerBackend.onWrite = { bytes ->
      if (bytes.toString(StandardCharsets.UTF_8).contains("[E0_STAGED]")) {
        e0CloseDuringEmit.compareAndSet(-1, e0.closeCount.get())
        app.stop()
      }
    }
    val swapThread = Thread {
      if (enteredApplyProbeSize.await(2, TimeUnit.SECONDS)) {
        app.swapProfile(p1, e1, targetFps = 60)
        e0CloseAfterSwap.set(e0.closeCount.get())
        resumeApplyProbeSize.countDown()
      }
    }
    swapThread.start()

    app.use { it.run(initialDocument = encodeGreetingDocument("ApplyProbeVsSwap")) }
    swapThread.join(2_000L)

    assertThat(probeTriggered.get()).isTrue()
    assertThat(pausedInApplyProbe.get()).isTrue()
    assertThat(e0CloseAfterSwap.get()).isEqualTo(0)
    assertThat(e0CloseDuringEmit.get()).isEqualTo(0)
    assertThat(e0.emitAfterClose.get()).isEqualTo(0)
    assertThat(e0.closeCount.get()).isEqualTo(1)
    assertThat(e1.emitAfterClose.get()).isEqualTo(0)
    assertThat(e1.closeCount.get()).isEqualTo(1)
  }

  private class GuardedCloseableEmitter(
    private val marker: String,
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
    }
  }
}
