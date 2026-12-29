package codes.ingram.rcli.lib

import androidx.compose.remote.core.operations.HapticFeedback
import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.ansi.emit.StandardFrameEmitter
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.ProfileCapabilities
import codes.ingram.rcli.core.profile.SupportLevel
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalFrameEmitter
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

class RcliTerminalAppConcurrencyTest {

  @Test
  fun swapProfile_repassingInitialFactoryAutoCloseableEmitter_keepsOpenAndClosesOnce() = runTimed {
    val p0 = NamedProfile("p0-factory", StandardTerminalProfile())
    val p1 = NamedProfile("p1-reswap", StandardTerminalProfile())
    val e0 = GuardedCloseableEmitter(marker = "[INIT_FACTORY]")
    val backend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    val swapped = AtomicBoolean(false)
    val closeCountAfterSwap = AtomicInteger(-1)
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
      val text = bytes.toString(StandardCharsets.UTF_8)
      if (text.contains("[INIT_FACTORY]") && swapped.compareAndSet(false, true)) {
        app.swapProfile(p1, e0, targetFps = 60)
        closeCountAfterSwap.set(e0.closeCount.get())
        app.stop()
      }
    }

    app.use { it.run(initialDocument = encodeGreetingDocument("RepassFactoryEmitter")) }

    assertThat(swapped.get()).isTrue()
    assertThat(closeCountAfterSwap.get()).isEqualTo(0)
    assertThat(app.currentProfile?.id).isEqualTo("p1-reswap")
    assertThat(e0.closeCount.get()).isEqualTo(1)
    assertThat(e0.emitAfterClose.get()).isEqualTo(0)
  }

  @Test
  fun swapProfile_sameProfileFailsBeforeInstallDuringProbe_preservesPreviousEmitter() = runTimed {
    val failNextLoad = AtomicBoolean(false)
    val base = StandardTerminalProfile()
    val p1 =
      object : TerminalProfile by base {
        override val id: String = "p1-flaky"

        override fun opcodeSupport(opcode: Int): SupportLevel {
          if (failNextLoad.compareAndSet(true, false)) error("simulated reload failure")
          return base.opcodeSupport(opcode)
        }
      }
    val e1 = GuardedCloseableEmitter(marker = "[E1_KEEP]")
    val e2 = GuardedCloseableEmitter(marker = "[E2_FAILED]")
    val probeTriggered = AtomicBoolean(false)
    val renderedE1 = AtomicBoolean(false)
    val renderedE2 = AtomicBoolean(false)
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
        failNextLoad.set(true)
        swapFailure = runCatching { app.swapProfile(p1, e2, targetFps = 60) }.exceptionOrNull()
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
      val text = bytes.toString(StandardCharsets.UTF_8)
      if (text.contains("[E2_FAILED]")) renderedE2.set(true)
      if (text.contains("[E1_KEEP]")) {
        renderedE1.set(true)
        app.stop()
      }
    }

    app.use { it.run(initialDocument = encodeGreetingDocument("SameProfileFailDuringProbe")) }

    assertThat(probeTriggered.get()).isTrue()
    assertThat(swapFailure).isInstanceOf(IllegalStateException::class.java)
    assertThat(renderedE1.get()).isTrue()
    assertThat(renderedE2.get()).isFalse()
    assertThat(app.currentProfile?.id).isEqualTo("p1-flaky")
    assertThat(e1.closeCount.get()).isEqualTo(1)
    assertThat(e1.emitAfterClose.get()).isEqualTo(0)
    assertThat(e2.closeCount.get()).isEqualTo(0)
  }

  @Test
  fun swapProfile_concurrentNonCloseableEmittersDuringProbe_preservesSessionWinner() = runTimed {
    val p2 = NamedProfile("p2-nc", StandardTerminalProfile())
    val p3 = NamedProfile("p3-nc", StandardTerminalProfile())
    val e2 = NonCloseableMarkerEmitter(marker = "[NC_P2]")
    val e3 = NonCloseableMarkerEmitter(marker = "[NC_P3]")
    val probeTriggered = AtomicBoolean(false)
    val renderedMarker = AtomicReference<String?>(null)
    val backend =
      TestTerminalBackend(
        initialSize = TerminalSize(40, 8),
        env = mapOf("COLORTERM" to "truecolor"),
      )
    lateinit var app: RcliTerminalApp
    backend.autoResponder = { bytes ->
      if (!probeTriggered.get() && bytes.toString(StandardCharsets.UTF_8).contains("\u001B[c")) {
        probeTriggered.set(true)
        val startGate = CountDownLatch(1)
        val t1 = Thread {
          startGate.await(2, TimeUnit.SECONDS)
          app.swapProfile(p2, e2, targetFps = 45)
        }
        val t2 = Thread {
          startGate.await(2, TimeUnit.SECONDS)
          app.swapProfile(p3, e3, targetFps = 60)
        }
        t1.start()
        t2.start()
        startGate.countDown()
        t1.join(2_000L)
        t2.join(2_000L)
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
    backend.onWrite = { bytes ->
      val text = bytes.toString(StandardCharsets.UTF_8)
      if (text.contains("[NC_P2]")) {
        renderedMarker.compareAndSet(null, "p2-nc")
        app.stop()
      } else if (text.contains("[NC_P3]")) {
        renderedMarker.compareAndSet(null, "p3-nc")
        app.stop()
      }
    }

    app.use { it.run(initialDocument = encodeGreetingDocument("ConcurrentNonCloseable")) }

    assertThat(probeTriggered.get()).isTrue()
    assertThat(renderedMarker.get()).isAnyOf("p2-nc", "p3-nc")
    assertThat(app.currentProfile?.id).isEqualTo(renderedMarker.get())
  }

  @Test
  fun swapProfile_concurrentSwapInFactoryDuringProbe_preservesExplicitAndClosesDiscarded() =
    runTimed {
      val p0 = NamedProfile("p0-init", StandardTerminalProfile())
      val pProbed = NamedProfile("p-probed", StandardTerminalProfile())
      val pExplicit = NamedProfile("p-explicit", StandardTerminalProfile())
      val e0 = GuardedCloseableEmitter(marker = "[E0]")
      val eProbed = GuardedCloseableEmitter(marker = "[E_PROBED_DISCARD]")
      val eExplicit = GuardedCloseableEmitter(marker = "[E_EXPLICIT]")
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
                TerminalRendererFactory { _, _ ->
                  if (factoryCalls.getAndIncrement() == 0) {
                    TerminalRenderer(p0, e0, 30)
                  } else {
                    app.swapProfile(pExplicit, eExplicit, targetFps = 60)
                    TerminalRenderer(pProbed, eProbed, 30)
                  }
                },
              protocol = TerminalProtocolOptions(probeCapabilities = true, probeTimeoutMs = 500L),
            ),
          backend = backend,
          clock = FakeTestClock(1_000L),
        )
      backend.onWrite = { bytes ->
        if (bytes.toString(StandardCharsets.UTF_8).contains("[E_EXPLICIT]")) {
          closeCountWhileRunning.compareAndSet(-1, eExplicit.closeCount.get())
          app.stop()
        }
      }

      app.use { it.run(initialDocument = encodeGreetingDocument("SwapInsideFactory")) }

      assertThat(probeTriggered.get()).isTrue()
      assertThat(factoryCalls.get()).isEqualTo(2)
      assertThat(closeCountWhileRunning.get()).isEqualTo(0)
      assertThat(app.currentProfile?.id).isEqualTo("p-explicit")
      assertThat(e0.closeCount.get()).isEqualTo(1)
      assertThat(e0.emitAfterClose.get()).isEqualTo(0)
      assertThat(eProbed.closeCount.get()).isEqualTo(1)
      assertThat(eProbed.emitAfterClose.get()).isEqualTo(0)
      assertThat(eExplicit.closeCount.get()).isEqualTo(1)
      assertThat(eExplicit.emitAfterClose.get()).isEqualTo(0)
    }

  @Test
  fun swapProfile_targetFpsOverrideWithThrowingCapabilities_succeedsWithoutReadingCapabilities():
    Unit = runTimed {
    val base = StandardTerminalProfile()
    val p0 = NamedProfile("p0-normal", base)
    val failCapabilities = AtomicBoolean(true)
    val capabilitiesReads = AtomicInteger(0)
    val throwingCapabilitiesProfile =
      object : TerminalProfile by base {
        override val id: String = "p-throwing-caps"
        override val capabilities: ProfileCapabilities
          get() {
            capabilitiesReads.incrementAndGet()
            if (failCapabilities.get()) error("simulated capabilities failure")
            return base.capabilities
          }
      }
    val e0 = GuardedCloseableEmitter(marker = "[E0_NORMAL]")
    val e1 = GuardedCloseableEmitter(marker = "[E1_OVERRIDE]")
    val backend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    val swapAttempted = AtomicBoolean(false)
    val readsDuringSwap = AtomicInteger(-1)
    val e0CloseAfterSwap = AtomicInteger(-1)
    val e1CloseWhileRunning = AtomicInteger(-1)
    lateinit var app: RcliTerminalApp
    app =
      RcliTerminalApp(
        config =
          RcliTerminalAppConfig(
            rendererFactory = TerminalRendererFactory { _, _ -> TerminalRenderer(p0, e0, 30) },
            protocol = TerminalProtocolOptions(probeCapabilities = false),
            targetFpsOverride = 30,
          ),
        backend = backend,
        clock = FakeTestClock(1_000L),
      )
    backend.onWrite = { bytes ->
      val text = bytes.toString(StandardCharsets.UTF_8)
      if (text.contains("[E0_NORMAL]") && swapAttempted.compareAndSet(false, true)) {
        app.swapProfile(throwingCapabilitiesProfile, e1, targetFps = null)
        readsDuringSwap.set(capabilitiesReads.get())
        failCapabilities.set(false)
        e0CloseAfterSwap.set(e0.closeCount.get())
        e1CloseWhileRunning.set(e1.closeCount.get())
        app.stop()
      }
    }

    app.use { it.run(initialDocument = encodeGreetingDocument("ThrowingCapsWithOverride")) }

    assertThat(swapAttempted.get()).isTrue()
    assertThat(readsDuringSwap.get()).isEqualTo(0)
    assertThat(e0CloseAfterSwap.get()).isEqualTo(1)
    assertThat(e1CloseWhileRunning.get()).isEqualTo(0)
    assertThat(app.currentProfile?.id).isEqualTo("p-throwing-caps")
    assertThat(e0.closeCount.get()).isEqualTo(1)
    assertThat(e0.emitAfterClose.get()).isEqualTo(0)
    assertThat(e1.closeCount.get()).isEqualTo(1)
    assertThat(e1.emitAfterClose.get()).isEqualTo(0)
  }

  @Test
  fun swapProfile_nullTargetFpsOverrideWithThrowingCapabilities_keepsPreviousEmitterOpen(): Unit =
    runTimed {
      val base = StandardTerminalProfile()
      val p0 = NamedProfile("p0-normal", base)
      val throwingCapabilitiesProfile =
        object : TerminalProfile by base {
          override val id: String = "p-throwing-caps"
          override val capabilities: ProfileCapabilities
            get() = error("simulated capabilities failure")
        }
      val e0 = GuardedCloseableEmitter(marker = "[E0_NORMAL]")
      val e1 = GuardedCloseableEmitter(marker = "[E1_REJECTED]")
      val backend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
      val swapAttempted = AtomicBoolean(false)
      val closeCountWhileRunning = AtomicInteger(-1)
      val swapFailure = AtomicReference<Throwable?>(null)
      lateinit var app: RcliTerminalApp
      app =
        RcliTerminalApp(
          config =
            RcliTerminalAppConfig(
              rendererFactory = TerminalRendererFactory { _, _ -> TerminalRenderer(p0, e0, 30) },
              protocol = TerminalProtocolOptions(probeCapabilities = false),
              targetFpsOverride = null,
            ),
          backend = backend,
          clock = FakeTestClock(1_000L),
        )
      backend.onWrite = { bytes ->
        if (
          bytes.toString(StandardCharsets.UTF_8).contains("[E0_NORMAL]") &&
            swapAttempted.compareAndSet(false, true)
        ) {
          swapFailure.set(
            runCatching { app.swapProfile(throwingCapabilitiesProfile, e1, targetFps = null) }
              .exceptionOrNull(),
          )
          closeCountWhileRunning.set(e0.closeCount.get())
          app.stop()
        }
      }

      app.use { it.run(initialDocument = encodeGreetingDocument("ThrowingCapsNoOverride")) }

      assertThat(swapAttempted.get()).isTrue()
      assertThat(swapFailure.get()).isInstanceOf(IllegalStateException::class.java)
      assertThat(closeCountWhileRunning.get()).isEqualTo(0)
      assertThat(app.currentProfile?.id).isEqualTo("p0-normal")
      assertThat(e0.closeCount.get()).isEqualTo(1)
      assertThat(e0.emitAfterClose.get()).isEqualTo(0)
      assertThat(e1.closeCount.get()).isEqualTo(0)
      assertThat(e1.emitAfterClose.get()).isEqualTo(0)
    }

  @Test
  fun swapProfile_concurrentSameAutoCloseableEmitter_keepsOpenAndClosesOnce() = runTimed {
    val base = StandardTerminalProfile()
    val p0 = NamedProfile("p0-init", base)
    val t1InToRenderer = CountDownLatch(1)
    val releaseT1 = CountDownLatch(1)
    val p1Delayed =
      object : TerminalProfile by base {
        override val id: String = "p1-delayed"
        override val capabilities: ProfileCapabilities
          get() {
            t1InToRenderer.countDown()
            releaseT1.await(2, TimeUnit.SECONDS)
            return base.capabilities
          }
      }
    val p2 = NamedProfile("p2-fast", base)
    val e0 = GuardedCloseableEmitter(marker = "[E0_INIT]")
    val eShared = GuardedCloseableEmitter(marker = "[E_SHARED]")
    val backend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    val started = AtomicBoolean(false)
    val sharedCloseWhileRunning = AtomicInteger(-1)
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
        bytes.toString(StandardCharsets.UTF_8).contains("[E0_INIT]") &&
          started.compareAndSet(false, true)
      ) {
        val t1 = Thread { app.swapProfile(p1Delayed, eShared, targetFps = null) }
        t1.start()
        assertThat(t1InToRenderer.await(2, TimeUnit.SECONDS)).isTrue()
        app.swapProfile(p2, eShared, targetFps = 60)
        releaseT1.countDown()
        t1.join(2_000L)
        sharedCloseWhileRunning.set(eShared.closeCount.get())
        app.stop()
      }
    }

    app.use { it.run(initialDocument = encodeGreetingDocument("ConcurrentSameEmitter")) }

    assertThat(started.get()).isTrue()
    assertThat(sharedCloseWhileRunning.get()).isEqualTo(0)
    assertThat(app.currentProfile?.id).isEqualTo("p1-delayed")
    assertThat(e0.closeCount.get()).isEqualTo(1)
    assertThat(e0.emitAfterClose.get()).isEqualTo(0)
    assertThat(eShared.closeCount.get()).isEqualTo(1)
    assertThat(eShared.emitAfterClose.get()).isEqualTo(0)
  }

  @Test
  fun swapProfile_concurrentRepassWhileAnotherSwapReplacesEmitter_keepsEmitterOpen() = runTimed {
    val base = StandardTerminalProfile()
    val p0 = NamedProfile("p0-init", base)
    val t1InToRenderer = CountDownLatch(1)
    val releaseT1 = CountDownLatch(1)
    val p1Delayed =
      object : TerminalProfile by base {
        override val id: String = "p1-repass"
        override val capabilities: ProfileCapabilities
          get() {
            t1InToRenderer.countDown()
            releaseT1.await(2, TimeUnit.SECONDS)
            return base.capabilities
          }
      }
    val p2 = NamedProfile("p2-replace", base)
    val e0 = GuardedCloseableEmitter(marker = "[E0_REPASS]")
    val e2 = GuardedCloseableEmitter(marker = "[E2_REPLACE]")
    val backend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    val started = AtomicBoolean(false)
    val e0CloseAfterReplace = AtomicInteger(-1)
    val e0CloseAfterRepass = AtomicInteger(-1)
    val e2CloseAfterRepass = AtomicInteger(-1)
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
        bytes.toString(StandardCharsets.UTF_8).contains("[E0_REPASS]") &&
          started.compareAndSet(false, true)
      ) {
        val t1 = Thread { app.swapProfile(p1Delayed, e0, targetFps = null) }
        t1.start()
        assertThat(t1InToRenderer.await(2, TimeUnit.SECONDS)).isTrue()
        app.swapProfile(p2, e2, targetFps = 60)
        e0CloseAfterReplace.set(e0.closeCount.get())
        releaseT1.countDown()
        t1.join(2_000L)
        e0CloseAfterRepass.set(e0.closeCount.get())
        e2CloseAfterRepass.set(e2.closeCount.get())
        app.stop()
      }
    }

    app.use { it.run(initialDocument = encodeGreetingDocument("ConcurrentRepassReplaced")) }

    assertThat(started.get()).isTrue()
    assertThat(e0CloseAfterReplace.get()).isEqualTo(0)
    assertThat(e0CloseAfterRepass.get()).isEqualTo(0)
    assertThat(e2CloseAfterRepass.get()).isEqualTo(1)
    assertThat(app.currentProfile?.id).isEqualTo("p1-repass")
    assertThat(e0.closeCount.get()).isEqualTo(1)
    assertThat(e0.emitAfterClose.get()).isEqualTo(0)
    assertThat(e2.closeCount.get()).isEqualTo(1)
    assertThat(e2.emitAfterClose.get()).isEqualTo(0)
  }

  @Test
  fun swapProfile_concurrentWithOnHapticSwapProfile_completesWithoutDeadlock() = runTimed {
    val p0 = NamedProfile("p0-init", StandardTerminalProfile())
    val p1 = NamedProfile("p1-haptic", StandardTerminalProfile())
    val p2 = NamedProfile("p2-concurrent", StandardTerminalProfile())
    val e0 = GuardedCloseableEmitter(marker = "[E0_INIT]")
    val e1 = GuardedCloseableEmitter(marker = "[E1_HAPTIC]")
    val e2 = GuardedCloseableEmitter(marker = "[E2_CONCURRENT]")
    val backend = TestTerminalBackend(initialSize = TerminalSize(40, 8))
    val hapticHandled = AtomicBoolean(false)
    val startConcurrent = CountDownLatch(1)
    val concurrentEntered = CountDownLatch(1)
    val concurrentError = AtomicReference<Throwable?>(null)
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
    val concurrentThread = Thread {
      try {
        if (startConcurrent.await(2, TimeUnit.SECONDS)) {
          concurrentEntered.countDown()
          app.swapProfile(p2, e2, targetFps = 60)
          app.stop()
        }
      } catch (e: IllegalStateException) {
        concurrentError.set(e)
      }
    }
    concurrentThread.start()
    val hapticDoc = encodeDocument { wb ->
      writeV8Header(wb, width = 160, height = 80)
      HapticFeedback.apply(wb, 1)
    }
    val triggered = AtomicBoolean(false)
    backend.onWrite = { bytes ->
      if (
        bytes.toString(StandardCharsets.UTF_8).contains("[E0_INIT]") &&
          triggered.compareAndSet(false, true)
      ) {
        app.setDocument(hapticDoc)
      }
    }

    app.use {
      it.run(
        initialDocument = encodeGreetingDocument("HapticInitial"),
        onHaptic = {
          if (hapticHandled.compareAndSet(false, true)) {
            startConcurrent.countDown()
            concurrentEntered.await(2, TimeUnit.SECONDS)
            Thread.sleep(30L)
            app.swapProfile(p1, e1, targetFps = 45)
          }
        },
      )
    }
    concurrentThread.join(2_000L)

    assertThat(concurrentThread.isAlive).isFalse()
    assertThat(hapticHandled.get()).isTrue()
    assertThat(concurrentError.get()).isNull()
    assertThat(app.currentProfile?.id).isEqualTo("p2-concurrent")
    assertThat(e0.closeCount.get()).isEqualTo(1)
    assertThat(e0.emitAfterClose.get()).isEqualTo(0)
    assertThat(e1.closeCount.get()).isEqualTo(1)
    assertThat(e1.emitAfterClose.get()).isEqualTo(0)
    assertThat(e2.closeCount.get()).isEqualTo(1)
    assertThat(e2.emitAfterClose.get()).isEqualTo(0)
  }

  private class NonCloseableMarkerEmitter(
    private val marker: String,
    private val delegate: TerminalFrameEmitter =
      StandardFrameEmitter(ansiLevel = AnsiLevel.TRUECOLOR, extendedUnderlines = false),
  ) : TerminalFrameEmitter {
    override fun emitFull(frame: TerminalFrame): String = marker + delegate.emitFull(frame)

    override fun emitDiff(previous: TerminalFrame?, current: TerminalFrame): String =
      delegate.emitDiff(previous, current)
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
