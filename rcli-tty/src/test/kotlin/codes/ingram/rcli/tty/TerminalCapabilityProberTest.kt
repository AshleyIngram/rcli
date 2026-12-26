package codes.ingram.rcli.tty

import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.TerminalTheme
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class TerminalCapabilityProberTest {
  @Test
  fun constructor_negativeTimeout_throwsIllegalArgument() {
    assertFailsWith<IllegalArgumentException> { TerminalCapabilityProber(timeoutMs = -1L) }
    assertFailsWith<IllegalArgumentException> { TerminalCapabilityProber(timeoutMs = -100L) }
  }

  @Test
  fun probe_closedBackend_throwsIllegalStateAcrossAllModes() {
    val closedDefault = TestTerminalBackend(env = mapOf("TERM" to "xterm-256color"))
    closedDefault.close()
    assertFailsWith<IllegalStateException> { TerminalCapabilityProber().probe(closedDefault) }
    assertFailsWith<IllegalStateException> {
      TerminalCapabilityProber(timeoutMs = 0L).probe(closedDefault)
    }

    val closedDumb = TestTerminalBackend(env = mapOf("TERM" to "dumb"))
    closedDumb.close()
    assertFailsWith<IllegalStateException> { TerminalCapabilityProber().probe(closedDumb) }
  }

  @Test
  fun detectAnsiLevel_envPrecedenceAndNegativeControls_mapsExactLevels() {
    fun detect(vararg pairs: Pair<String, String>): AnsiLevel {
      val map = mapOf(*pairs)
      return TerminalCapabilityProber.detectAnsiLevel(map::get)
    }

    assertThat(detect("NO_COLOR" to "1", "COLORTERM" to "truecolor")).isEqualTo(AnsiLevel.NONE)
    assertThat(detect("NO_COLOR" to "", "COLORTERM" to "truecolor")).isEqualTo(AnsiLevel.TRUECOLOR)
    assertThat(detect("TERM" to "dumb", "COLORTERM" to "truecolor")).isEqualTo(AnsiLevel.NONE)
    assertThat(detect("COLORTERM" to " TrueColor ")).isEqualTo(AnsiLevel.TRUECOLOR)
    assertThat(detect("COLORTERM" to "24bit")).isEqualTo(AnsiLevel.TRUECOLOR)
    assertThat(detect("TERM" to "xterm-direct")).isEqualTo(AnsiLevel.TRUECOLOR)
    assertThat(detect("TERM" to "xterm-kitty")).isEqualTo(AnsiLevel.TRUECOLOR)
    assertThat(detect("TERM" to "xterm-ghostty")).isEqualTo(AnsiLevel.TRUECOLOR)
    assertThat(detect("TERM" to "foot-extra")).isEqualTo(AnsiLevel.TRUECOLOR)
    assertThat(detect("TERM_PROGRAM" to "iTerm.app")).isEqualTo(AnsiLevel.TRUECOLOR)
    assertThat(detect("TERM_PROGRAM" to "WezTerm")).isEqualTo(AnsiLevel.TRUECOLOR)
    assertThat(detect("WT_SESSION" to "guid-123")).isEqualTo(AnsiLevel.TRUECOLOR)
    assertThat(detect("KITTY_WINDOW_ID" to "1")).isEqualTo(AnsiLevel.TRUECOLOR)
    // Negative control: inherited KITTY_WINDOW_ID inside tmux does not grant truecolor.
    assertThat(
        detect(
          "KITTY_WINDOW_ID" to "1",
          "TMUX" to "/tmp/tmux-1000/default",
          "TERM" to "screen-256color",
        ),
      )
      .isEqualTo(AnsiLevel.ANSI256)
    assertThat(detect("TERM" to "xterm-256color")).isEqualTo(AnsiLevel.ANSI256)
    assertThat(detect("TERM_PROGRAM" to "Apple_Terminal")).isEqualTo(AnsiLevel.ANSI256)
    assertThat(detect("TERM" to "xterm")).isEqualTo(AnsiLevel.ANSI16)
    assertThat(detect("TERM" to "linux")).isEqualTo(AnsiLevel.ANSI16)
    assertThat(detect("TERM" to "unknown")).isEqualTo(AnsiLevel.NONE)
    assertThat(detect()).isEqualTo(AnsiLevel.NONE)
  }

  @Test
  fun probe_fullKittyTerminal_parsesAllCapabilitiesInSingleBatchAndExitsEarly() {
    val writeCount = AtomicInteger(0)
    val response =
      "\u001B[6;32;16t" +
        "\u001B[4;768;1280t" +
        "\u001B[?2026;2\$y" +
        "\u001B[?2031;2\$y" +
        "\u001B[?2048;1\$y" +
        "\u001B[?997;1n" +
        "\u001B_Gi=31;OK\u001B\\" +
        "\u001B[?0u" +
        "\u001B[24;1R\u001B[24;3R\u001B[24;1R\u001B[23;3R" +
        "\u001B[?62;c"
    val backend =
      TestTerminalBackend(
        initialSize = TerminalSize(80, 24),
        env = mapOf("TERM" to "xterm-kitty", "COLORTERM" to "truecolor"),
        onWrite = { writeCount.incrementAndGet() },
        autoResponder = { response.toByteArray(StandardCharsets.UTF_8) },
      )

    backend.use {
      val startNanos = System.nanoTime()
      val caps = TerminalCapabilityProber(timeoutMs = 5_000L).probe(it)
      val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

      assertThat(writeCount.get()).isEqualTo(1)
      assertThat(it.flushCount).isEqualTo(1)
      val written = it.writtenText()
      assertThat(written).contains("\u001B[16t")
      assertThat(written).contains("\u001B[14t")
      assertThat(written).contains("\u001B[?2026\$p")
      assertThat(written).contains("\u001B[?2031\$p")
      assertThat(written).contains("\u001B[?2048\$p")
      assertThat(written).contains("\u001B[?996n")
      assertThat(written).contains("\u001B_Gi=31,s=1,v=1,a=q,t=d,f=24;AAAA\u001B\\")
      assertThat(written).doesNotContain("q=1")
      assertThat(written).doesNotContain("q=2")
      assertThat(written).contains("\u001B[?u")
      assertThat(written).contains("\u001B7\r\u001B[6n\u001B]66;w=2; \u001B\\\u001B[6n\r\u001B[K")
      assertThat(written).contains("\u001B[6n\u001B]66;s=2; \u001B\\\u001B[6n\r\u001B[K\u001B8")
      assertThat(written).endsWith("\u001B[c")
      assertThat(elapsedMs).isLessThan(1_000L)
      assertThat(caps.ansiLevel).isEqualTo(AnsiLevel.TRUECOLOR)
      assertThat(caps.cellPixelWidth).isEqualTo(16)
      assertThat(caps.cellPixelHeight).isEqualTo(32)
      assertThat(caps.windowPixelWidth).isEqualTo(1280)
      assertThat(caps.windowPixelHeight).isEqualTo(768)
      assertThat(caps.synchronizedOutput).isTrue()
      assertThat(caps.themeEvents).isTrue()
      assertThat(caps.inBandResize).isTrue()
      assertThat(caps.theme).isEqualTo(TerminalTheme.DARK)
      assertThat(caps.kittyGraphics).isTrue()
      assertThat(caps.kittyKeyboard).isTrue()
      assertThat(caps.kittyTextSizingWidth).isTrue()
      assertThat(caps.kittyTextSizingScale).isTrue()
      assertThat(caps.supportsKittyProfile).isTrue()
      assertThat(caps.toTerminalMetrics(it.size()).density).isEqualTo(2.0f)
    }
  }

  @Test
  fun probe_ghosttyXtermTmuxAndMinimalTerminals_detectsExactFeatureSubsets() {
    val ghosttyReply =
      "\u001B[6;24;12t\u001B[?2026;2\$y\u001B[?2031;3\$y\u001B[?2048;2\$y\u001B[?997;2n" +
        "\u001B_Gi=31;OK\u001B\\\u001B[?1u" +
        "\u001B[1;1R\u001B[1;1R\u001B[1;1R\u001B[1;1R\u001B[?62;22c"
    val ghostty =
      probeWith(
        env = mapOf("TERM" to "xterm-ghostty", "TERM_PROGRAM" to "ghostty"),
        reply = ghosttyReply,
      )
    assertThat(ghostty.ansiLevel).isEqualTo(AnsiLevel.TRUECOLOR)
    assertThat(ghostty.theme).isEqualTo(TerminalTheme.LIGHT)
    assertThat(ghostty.kittyGraphics).isTrue()
    assertThat(ghostty.kittyKeyboard).isTrue()
    assertThat(ghostty.kittyTextSizingWidth).isFalse()
    assertThat(ghostty.kittyTextSizingScale).isFalse()

    val xterm =
      probeWith(
        env = mapOf("TERM" to "xterm-256color"),
        reply = "\u001B[6;18;9t\u001B[?64;1;2c",
      )
    assertThat(xterm.ansiLevel).isEqualTo(AnsiLevel.ANSI256)
    assertThat(xterm.cellPixelWidth).isEqualTo(9)
    assertThat(xterm.cellPixelHeight).isEqualTo(18)
    assertThat(xterm.synchronizedOutput).isFalse()
    assertThat(xterm.kittyGraphics).isFalse()

    // tmux inherits KITTY_WINDOW_ID but blocks Kitty graphics: must NOT fabricate kittyGraphics.
    val tmux =
      probeWith(
        env = mapOf("TERM" to "tmux-256color", "TMUX" to "/tmp/tmux", "KITTY_WINDOW_ID" to "7"),
        reply = "\u001B[?2026;2\$y\u001B[?1;2c",
      )
    assertThat(tmux.ansiLevel).isEqualTo(AnsiLevel.ANSI256)
    assertThat(tmux.synchronizedOutput).isTrue()
    assertThat(tmux.kittyGraphics).isFalse()
    assertThat(tmux.kittyKeyboard).isFalse()

    val minimal = probeWith(env = mapOf("TERM" to "xterm"), reply = "\u001B[1;2c")
    assertThat(minimal).isEqualTo(TerminalCapabilities(ansiLevel = AnsiLevel.ANSI16))
  }

  @Test
  fun probe_dumbTerminalAndEmptyEnv_skipsWireIoAndRawMode() {
    for (env in listOf(mapOf("TERM" to "dumb", "COLORTERM" to "truecolor"), emptyMap())) {
      TestTerminalBackend(env = env).use { backend ->
        val caps = TerminalCapabilityProber(timeoutMs = 5_000L).probe(backend)
        assertThat(caps).isEqualTo(TerminalCapabilities(ansiLevel = AnsiLevel.NONE))
        assertThat(backend.writtenBytes()).isEmpty()
        assertThat(backend.flushCount).isEqualTo(0)
        assertThat(backend.rawModeTransitions).isEqualTo(0)
      }
    }
  }

  @Test
  fun probe_noColorWithActiveTerm_forcesAnsiNoneButStillProbesWireCapabilities() {
    val caps =
      probeWith(
        env = mapOf("NO_COLOR" to "1", "TERM" to "xterm-256color"),
        reply = "\u001B[6;20;10t\u001B[?2026;2\$y\u001B[?997;1n\u001B[?62c",
      )
    assertThat(caps.ansiLevel).isEqualTo(AnsiLevel.NONE)
    assertThat(caps.cellPixelWidth).isEqualTo(10)
    assertThat(caps.cellPixelHeight).isEqualTo(20)
    assertThat(caps.synchronizedOutput).isTrue()
    assertThat(caps.theme).isEqualTo(TerminalTheme.DARK)
  }

  @Test
  fun probe_zeroTimeout_skipsWireIoAndRawModeReturnsEnvFallback() {
    TestTerminalBackend(env = mapOf("TERM" to "xterm-256color", "COLORTERM" to "truecolor")).use {
      val caps = TerminalCapabilityProber(timeoutMs = 0L).probe(it)
      assertThat(caps).isEqualTo(TerminalCapabilities(ansiLevel = AnsiLevel.TRUECOLOR))
      assertThat(it.writtenBytes()).isEmpty()
      assertThat(it.flushCount).isEqualTo(0)
      assertThat(it.rawModeTransitions).isEqualTo(0)
    }
  }

  @Test
  fun probe_narrowTerminalOrDisabledTextSizing_omitsOsc66SequenceFromBatch() {
    val cprReply = "\u001B[1;1R\u001B[1;3R\u001B[1;1R\u001B[1;3R\u001B[?62c"

    TestTerminalBackend(
        initialSize = TerminalSize(2, 24),
        env = mapOf("TERM" to "xterm-kitty"),
        autoResponder = { cprReply.toByteArray(StandardCharsets.UTF_8) },
      )
      .use { narrow ->
        val caps = TerminalCapabilityProber().probe(narrow)
        assertThat(narrow.writtenText()).doesNotContain("\u001B]66;")
        assertThat(caps.kittyTextSizingWidth).isFalse()
        assertThat(caps.kittyTextSizingScale).isFalse()
      }

    TestTerminalBackend(
        initialSize = TerminalSize(80, 24),
        env = mapOf("TERM" to "xterm-kitty"),
        autoResponder = { cprReply.toByteArray(StandardCharsets.UTF_8) },
      )
      .use { disabled ->
        val caps = TerminalCapabilityProber(probeTextSizing = false).probe(disabled)
        assertThat(disabled.writtenText()).doesNotContain("\u001B]66;")
        assertThat(caps.kittyTextSizingWidth).isFalse()
        assertThat(caps.kittyTextSizingScale).isFalse()
      }

    TestTerminalBackend(
        initialSize = TerminalSize(3, 24),
        env = mapOf("TERM" to "xterm-kitty"),
        autoResponder = { cprReply.toByteArray(StandardCharsets.UTF_8) },
      )
      .use { minWidth ->
        val caps = TerminalCapabilityProber().probe(minWidth)
        assertThat(minWidth.writtenText()).contains("\u001B]66;")
        assertThat(caps.kittyTextSizingWidth).isTrue()
        assertThat(caps.kittyTextSizingScale).isTrue()
      }
  }

  @Test
  fun probe_trailingKeystrokesAfterDa1_leavesSubsequentBytesUntouchedInStream() {
    val payload = "\u001B[?2026;2\$y\u001B[?62;chello\u001B[A"
    TestTerminalBackend(
        env = mapOf("TERM" to "xterm-256color"),
        autoResponder = { payload.toByteArray(StandardCharsets.UTF_8) },
      )
      .use { backend ->
        val caps = TerminalCapabilityProber().probe(backend)
        assertThat(caps.synchronizedOutput).isTrue()

        val expectedTrailing = "hello\u001B[A".toByteArray(StandardCharsets.UTF_8)
        val remaining = ByteArray(expectedTrailing.size) { backend.readByte(50L).toByte() }
        assertThat(remaining).isEqualTo(expectedTrailing)
      }
  }

  @Test
  fun probe_interleavedNoiseAndOutOfOrderReplies_parsesAllValidCapabilities() {
    val reply =
      "abc\u001B[A中\u001B[?0u" +
        "xyz\u001B_Gi=31;OK\u001B\\" +
        "\u001B[?997;2n\u001B[6;22;11t\u001B[?62;c"
    val caps = probeWith(env = mapOf("TERM" to "xterm-256color"), reply = reply)
    assertThat(caps.kittyKeyboard).isTrue()
    assertThat(caps.kittyGraphics).isTrue()
    assertThat(caps.theme).isEqualTo(TerminalTheme.LIGHT)
    assertThat(caps.cellPixelWidth).isEqualTo(11)
    assertThat(caps.cellPixelHeight).isEqualTo(22)
  }

  @Test
  fun probe_rawModeLifecycle_restoresWhenEnteredAndPreservesWhenAlreadyActive() {
    var rawDuringWrite = false
    lateinit var fresh: TestTerminalBackend
    fresh =
      TestTerminalBackend(
        env = mapOf("TERM" to "xterm-256color"),
        onWrite = { rawDuringWrite = fresh.isRawMode },
        autoResponder = { "\u001B[?62c".toByteArray(StandardCharsets.UTF_8) },
      )
    fresh.use {
      TerminalCapabilityProber().probe(it)
      assertThat(rawDuringWrite).isTrue()
      assertThat(it.isRawMode).isFalse()
      assertThat(it.rawModeTransitions).isEqualTo(2)
    }

    TestTerminalBackend(
        env = mapOf("TERM" to "xterm-256color"),
        autoResponder = { "\u001B[?62c".toByteArray(StandardCharsets.UTF_8) },
      )
      .use { alreadyRaw ->
        alreadyRaw.enterRawMode()
        TerminalCapabilityProber().probe(alreadyRaw)
        assertThat(alreadyRaw.isRawMode).isTrue()
        assertThat(alreadyRaw.rawModeTransitions).isEqualTo(1)
      }

    // Verify JLine attribute restoration headlessly via ObservingDumbTerminal.
    val replyBytes = "\u001B[?2026;2\$y\u001B[?62c".toByteArray(StandardCharsets.UTF_8)
    val terminal =
      ObservingDumbTerminal(
        input = ByteArrayInputStream(replyBytes),
        output = ByteArrayOutputStream(),
        seedCanonicalFlags = true,
      )
    JLineTerminalBackend(
        terminal = terminal,
        envLookup = { if (it == "TERM") "xterm-256color" else null },
        shutdownHookRegistry = RecordingShutdownHookRegistry(),
      )
      .use { jlineBackend ->
        val caps = TerminalCapabilityProber().probe(jlineBackend)
        assertThat(caps.synchronizedOutput).isTrue()
        assertThat(jlineBackend.isRawMode).isFalse()
        assertThat(terminal.events)
          .containsAtLeast(
            "setAttributes(icanon=false,echo=false,isig=false)",
            "setAttributes(icanon=true,echo=true,isig=true)",
          )
          .inOrder()
      }
  }

  @Test
  fun probe_readFailureAfterEnteringRawMode_restoresRawModeAndPropagatesError() {
    val delegate = TestTerminalBackend(env = mapOf("TERM" to "xterm-256color"))
    val failingRead =
      SpyBackend(delegate = delegate, onRead = { throw IOException("primary read failure") })
    val thrown = assertFailsWith<IOException> { TerminalCapabilityProber().probe(failingRead) }
    assertThat(thrown.message).isEqualTo("primary read failure")
    assertThat(delegate.isRawMode).isFalse()
    assertThat(delegate.rawModeTransitions).isEqualTo(2)
  }

  @Test
  fun probe_exitRawModeFailureDuringErrorCleanup_propagatesPrimaryError() {
    val secondaryFailures =
      listOf<Throwable>(
        IOException("secondary cleanup error"),
        UnsupportedOperationException("secondary runtime cleanup error"),
      )
    for (secondary in secondaryFailures) {
      val delegate = TestTerminalBackend(env = mapOf("TERM" to "xterm-256color"))
      val doubleFailure =
        SpyBackend(
          delegate = delegate,
          onRead = { throw IOException("primary read error") },
          onExitRaw = { throw secondary },
        )
      val primary = assertFailsWith<IOException> { TerminalCapabilityProber().probe(doubleFailure) }
      assertThat(primary.message).isEqualTo("primary read error")
      assertThat(primary.suppressed).asList().containsExactly(secondary)
    }
  }

  @Test
  fun probe_subMillisecondRemainingDeadline_passesAtLeastOneMsToReadByte() {
    val recordedTimeouts = mutableListOf<Long>()
    var nowNanos = 1_000_000L
    val delegate = TestTerminalBackend(env = mapOf("TERM" to "xterm-256color"))
    val spy =
      SpyBackend(
        delegate = delegate,
        onRead = { timeout ->
          recordedTimeouts.add(timeout)
          when (recordedTimeouts.size) {
            1 -> {
              nowNanos += 4_900_000L // 0.1 ms remaining out of 5 ms budget
              'x'.code
            }
            else -> TerminalBackend.READ_TIMEOUT
          }
        },
      )

    TerminalCapabilityProber(timeoutMs = 5L, probeTextSizing = false, clockNanos = { nowNanos })
      .probe(spy)
    assertThat(recordedTimeouts).containsExactly(5L, 1L).inOrder()
  }

  @Test
  fun probe_frozenClockWithReadTimeout_exitsCleanlyPreservingPartialCapabilities() {
    val partial = "\u001B[?2026;2\$y".toByteArray(StandardCharsets.UTF_8)
    var index = 0
    val spy =
      SpyBackend(
        delegate = TestTerminalBackend(env = mapOf("TERM" to "xterm-256color")),
        onRead = {
          if (index < partial.size) partial[index++].toInt() and 0xFF
          else TerminalBackend.READ_TIMEOUT
        },
      )

    val caps =
      TerminalCapabilityProber(timeoutMs = 50L, probeTextSizing = false, clockNanos = { 42L })
        .probe(spy)
    assertThat(caps.synchronizedOutput).isTrue()
    assertThat(index).isEqualTo(partial.size)
  }

  @Test
  fun probe_slowDripAcrossNanoTimeWraparound_stopsAtMonotonicDeadline() {
    var nowNanos = Long.MAX_VALUE - 2_000_000L
    val stream = "\u001B[?2026;2\$y".toByteArray(StandardCharsets.UTF_8)
    var readCalls = 0
    val spy =
      SpyBackend(
        delegate = TestTerminalBackend(env = mapOf("TERM" to "xterm-256color")),
        onRead = {
          val byte = if (readCalls < stream.size) stream[readCalls].toInt() and 0xFF else 'x'.code
          readCalls++
          nowNanos += 1_000_000L // advances 1ms per byte across Long.MAX_VALUE wrap
          byte
        },
      )

    val caps =
      TerminalCapabilityProber(timeoutMs = 20L, probeTextSizing = false, clockNanos = { nowNanos })
        .probe(spy)
    assertThat(readCalls).isEqualTo(20)
    assertThat(caps.synchronizedOutput).isTrue()
  }

  @Test
  fun probe_eofBeforeDa1_preservesParsedCapabilitiesAndExits() {
    TestTerminalBackend(env = mapOf("TERM" to "xterm-256color")).use { backend ->
      backend.pushInput("\u001B[?2031;2\$y\u001B[?997;1n")
      backend.pushEof()
      val caps = TerminalCapabilityProber(timeoutMs = 5_000L).probe(backend)
      assertThat(caps.themeEvents).isTrue()
      assertThat(caps.theme).isEqualTo(TerminalTheme.DARK)
    }
  }

  @Test
  fun probe_infiniteGarbageFloodWithoutDa1_stopsAtMaxProbeBytes() {
    var readCalls = 0
    val spy =
      SpyBackend(
        delegate = TestTerminalBackend(env = mapOf("TERM" to "xterm-256color")),
        onRead = {
          readCalls++
          'x'.code
        },
      )

    val caps =
      TerminalCapabilityProber(timeoutMs = 5_000L, probeTextSizing = false, clockNanos = { 0L })
        .probe(spy)
    assertThat(readCalls).isEqualTo(TerminalCapabilityProber.MAX_PROBE_BYTES)
    assertThat(caps).isEqualTo(TerminalCapabilities(ansiLevel = AnsiLevel.ANSI256))
  }

  @Test
  fun probe_reusedProberInstance_doesNotLeakCapabilitiesAcrossBackends() {
    val prober = TerminalCapabilityProber(timeoutMs = 50L)
    val first =
      TestTerminalBackend(
        env = mapOf("TERM" to "xterm-kitty"),
        autoResponder = {
          ("\u001B[6;24;12t\u001B[?2026;2\$y\u001B[?997;1n" +
              "\u001B_Gi=31;OK\u001B\\\u001B[?0u\u001B[?62c")
            .toByteArray(StandardCharsets.UTF_8)
        },
      )
    val second =
      TestTerminalBackend(
        env = mapOf("TERM" to "xterm"),
        autoResponder = { "\u001B[?62c".toByteArray(StandardCharsets.UTF_8) },
      )

    first.use { backend ->
      val firstCaps = prober.probe(backend)
      assertThat(firstCaps.kittyGraphics).isTrue()
      assertThat(firstCaps.synchronizedOutput).isTrue()
    }
    second.use { backend ->
      val secondCaps = prober.probe(backend)
      assertThat(secondCaps).isEqualTo(TerminalCapabilities(ansiLevel = AnsiLevel.ANSI16))
    }
  }

  private fun probeWith(env: Map<String, String>, reply: String): TerminalCapabilities =
    TestTerminalBackend(
        env = env,
        autoResponder = { reply.toByteArray(StandardCharsets.UTF_8) },
      )
      .use { TerminalCapabilityProber(timeoutMs = 1_000L).probe(it) }

  private class SpyBackend(
    private val delegate: TestTerminalBackend,
    private val onRead: (Long) -> Int,
    private val onExitRaw: (() -> Unit)? = null,
  ) : TerminalBackend by delegate {
    override fun readByte(timeoutMs: Long): Int {
      require(timeoutMs >= 1L) { "timeoutMs must be >= 1, was $timeoutMs" }
      return onRead(timeoutMs)
    }

    override fun exitRawMode() {
      onExitRaw?.invoke()
      delegate.exitRawMode()
    }
  }
}
