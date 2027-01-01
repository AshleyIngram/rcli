package codes.ingram.rcli.tty

import com.google.common.truth.Truth.assertThat
import kotlin.test.Test

class TmuxPassthroughTtyTest {
  @Test
  fun probe_tmuxEnvPresentOrAbsent_wrapsApcAndOsc66OnlyInsideTmux() {
    val tmuxBackend =
      TestTerminalBackend(
        initialSize = TerminalSize(80, 24),
        env = mapOf("TERM" to "tmux-256color", "TMUX" to "/tmp/tmux-1000/default,1234,0"),
      )
    tmuxBackend.pushInput("\u001B_Gi=31;OK\u001B\\\u001B[?62c")
    val tmuxCaps = TerminalCapabilityProber(timeoutMs = 100L).probe(tmuxBackend)
    val tmuxProbeWire = tmuxBackend.writtenText()
    assertThat(tmuxCaps.tmuxPassthrough).isTrue()
    assertThat(tmuxCaps.kittyGraphics).isTrue()
    assertThat(tmuxProbeWire)
      .contains("\u001BPtmux;\u001B\u001B_Gi=31,s=1,v=1,a=q,t=d,f=24;AAAA\u001B\u001B\\\u001B\\")
    assertThat(tmuxProbeWire).contains("\u001BPtmux;\u001B\u001B]66;w=2; \u001B\u001B\\\u001B\\")
    assertThat(tmuxProbeWire).contains("\u001BPtmux;\u001B\u001B]66;s=2; \u001B\u001B\\\u001B\\")
    // Plain CSI queries stay unwrapped.
    assertThat(tmuxProbeWire).contains("\u001B[16t\u001B[14t")

    // Negative control: blank or absent TMUX env emits raw probes and tmuxPassthrough = false.
    val directBackend =
      TestTerminalBackend(
        initialSize = TerminalSize(80, 24),
        env = mapOf("TERM" to "xterm-kitty", "TMUX" to "   "),
      )
    directBackend.pushInput("\u001B[?62c")
    val directCaps = TerminalCapabilityProber(timeoutMs = 100L).probe(directBackend)
    assertThat(directCaps.tmuxPassthrough).isFalse()
    assertThat(directBackend.writtenText()).doesNotContain("\u001BPtmux;")
  }

  @Test
  fun resolveModesAndExitSequence_tmuxPassthroughAutoAndOverrides_wrapsClearGraphicsCorrectly() {
    val tmuxCaps = TerminalCapabilities(kittyGraphics = true, tmuxPassthrough = true)
    val autoModes =
      TerminalSessionVt.resolveModes(
        TerminalSessionMode.Fullscreen,
        tmuxCaps,
        TerminalProtocolOptions(),
      )
    assertThat(autoModes.tmuxPassthrough).isTrue()
    val exitWrapped =
      TerminalSessionVt.buildExitSequence(
        autoModes,
        TerminalSessionMode.Fullscreen,
        inlineDrawnRows = 0,
        clearKittyGraphics = true,
      )
    assertThat(exitWrapped).contains("\u001BPtmux;\u001B\u001B_Ga=d,d=A,q=2\u001B\u001B\\\u001B\\")

    // Explicit override false suppresses DCS wrapping even when capabilities.tmuxPassthrough=true.
    val forcedOff =
      TerminalSessionVt.resolveModes(
        TerminalSessionMode.Fullscreen,
        tmuxCaps,
        TerminalProtocolOptions(tmuxPassthrough = false),
      )
    assertThat(forcedOff.tmuxPassthrough).isFalse()
    val exitRaw =
      TerminalSessionVt.buildExitSequence(
        forcedOff,
        TerminalSessionMode.Fullscreen,
        inlineDrawnRows = 0,
        clearKittyGraphics = true,
      )
    assertThat(exitRaw).contains(TerminalSessionVt.KITTY_CLEAR_GRAPHICS)
    assertThat(exitRaw).doesNotContain("\u001BPtmux;")
  }

  @Test
  fun probe_envOnlyDumbAndExplicitOverride_respectsTmuxPassthroughFlag() {
    val envOnlyBackend =
      TestTerminalBackend(
        initialSize = TerminalSize(80, 24),
        env = mapOf("TERM" to "tmux-256color", "TMUX" to "/tmp/tmux,1,0"),
      )
    assertThat(TerminalCapabilityProber(timeoutMs = 0L).probe(envOnlyBackend).tmuxPassthrough)
      .isTrue()
    assertThat(envOnlyBackend.writtenText()).isEmpty()

    val dumbBackend =
      TestTerminalBackend(
        initialSize = TerminalSize(80, 24),
        env = mapOf("TERM" to "dumb", "TMUX" to "/tmp/tmux,1,0"),
      )
    assertThat(TerminalCapabilityProber(timeoutMs = 100L).probe(dumbBackend).tmuxPassthrough)
      .isTrue()
    assertThat(dumbBackend.writtenText()).isEmpty()

    // Explicit tmuxPassthrough = false suppresses DCS wrapping even when $TMUX is set.
    val overrideOff =
      TestTerminalBackend(
        initialSize = TerminalSize(80, 24),
        env = mapOf("TERM" to "tmux-256color", "TMUX" to "/tmp/tmux,1,0"),
      )
    overrideOff.pushInput("\u001B[?62c")
    val offCaps =
      TerminalCapabilityProber(timeoutMs = 100L, tmuxPassthrough = false).probe(overrideOff)
    assertThat(offCaps.tmuxPassthrough).isFalse()
    assertThat(overrideOff.writtenText()).doesNotContain("\u001BPtmux;")

    // Explicit tmuxPassthrough = true enables DCS wrapping even without $TMUX.
    val overrideOn =
      TestTerminalBackend(
        initialSize = TerminalSize(80, 24),
        env = mapOf("TERM" to "xterm-256color"),
      )
    overrideOn.pushInput("\u001B[?62c")
    val onCaps =
      TerminalCapabilityProber(timeoutMs = 100L, tmuxPassthrough = true).probe(overrideOn)
    assertThat(onCaps.tmuxPassthrough).isTrue()
    assertThat(overrideOn.writtenText()).contains("\u001BPtmux;")
  }

  @Test
  fun terminalSession_tmuxPassthroughOverride_propagatesToRendererFactoryAndProfileSwapClear() {
    val observedCaps = mutableListOf<TerminalCapabilities>()
    val backend =
      TestTerminalBackend(
        initialSize = TerminalSize(20, 6),
        env = mapOf("TERM" to "xterm-256color"),
      )
    val baseProfile = codes.ingram.rcli.ansi.StandardTerminalProfile()
    val inlineGraphicsProfile =
      object : codes.ingram.rcli.core.profile.TerminalProfile by baseProfile {
        override val capabilities = baseProfile.capabilities.copy(inlineGraphics = true)
      }
    val fakeEmitter =
      object : codes.ingram.rcli.core.surface.TerminalFrameEmitter {
        override fun emitFull(frame: codes.ingram.rcli.core.surface.TerminalFrame): String = "X"

        override fun emitDiff(
          previous: codes.ingram.rcli.core.surface.TerminalFrame?,
          current: codes.ingram.rcli.core.surface.TerminalFrame,
        ): String = "X"
      }
    val session =
      TerminalSession(
        backend = backend,
        config =
          TerminalSessionConfig(
            capabilities = TerminalCapabilities(kittyGraphics = true, tmuxPassthrough = false),
            protocol = TerminalProtocolOptions(tmuxPassthrough = true),
            rendererFactory =
              TerminalRendererFactory { caps, _ ->
                observedCaps.add(caps)
                TerminalRenderer(inlineGraphicsProfile, fakeEmitter)
              },
          ),
      )
    try {
      assertThat(observedCaps.last().tmuxPassthrough).isTrue()
      // Swap from inline-graphics profile to standard profile triggers pendingGraphicsClear.
      session.swapProfile(baseProfile, fakeEmitter)
      val wb = androidx.compose.remote.core.WireBuffer()
      wb.start(androidx.compose.remote.core.Operations.HEADER)
      wb.writeInt(76283905)
      wb.writeInt(2)
      wb.writeInt(0)
      wb.writeInt(2)
      wb.writeShort(androidx.compose.remote.core.operations.Header.DOC_WIDTH.toInt())
      wb.writeShort(Int.SIZE_BYTES)
      wb.writeInt(160)
      wb.writeShort(androidx.compose.remote.core.operations.Header.DOC_HEIGHT.toInt())
      wb.writeShort(Int.SIZE_BYTES)
      wb.writeInt(64)
      session.setDocument(wb.buffer.copyOf(wb.size()))
      backend.pushEof()
      kotlinx.coroutines.runBlocking { session.run() }
      assertThat(backend.writtenText())
        .contains("\u001BPtmux;\u001B\u001B_Ga=d,d=A,q=2\u001B\u001B\\\u001B\\")
    } finally {
      session.close()
    }
  }
}
