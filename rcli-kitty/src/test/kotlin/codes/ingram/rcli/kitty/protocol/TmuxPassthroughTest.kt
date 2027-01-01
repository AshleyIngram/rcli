package codes.ingram.rcli.kitty.protocol

import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CellRect
import codes.ingram.rcli.core.surface.GraphicsLayer
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TextScale
import codes.ingram.rcli.kitty.KittyFrameEmitter
import codes.ingram.rcli.kitty.KittyFrameEmitterConfig
import com.google.common.truth.Truth.assertThat
import kotlin.test.Test

class TmuxPassthroughTest {
  @Test
  fun wrap_apcAndEmptyString_doublesInnerEscapesAndPreservesEmpty() {
    assertThat(TmuxPassthrough.wrap("")).isEqualTo("")
    val apc = "\u001b_Ga=d,d=A,q=2\u001b\\"
    assertThat(TmuxPassthrough.wrap(apc))
      .isEqualTo("\u001bPtmux;\u001b\u001b_Ga=d,d=A,q=2\u001b\u001b\\\u001b\\")
  }

  @Test
  fun kittyGraphicsEncoder_tmuxPassthroughEnabled_wrapsEachApcChunkAndKeepsCupUnwrapped() {
    val encoder = KittyGraphicsEncoder(compress = false, tmuxPassthrough = true)
    val del = encoder.encodeDeleteAll(freeData = true)
    assertThat(del).startsWith("\u001bPtmux;\u001b\u001b_Ga=d,d=A")
    assertThat(del).endsWith("\u001b\u001b\\\u001b\\")

    val place = encoder.encodePlace(imageId = 1, placementId = 1, bounds = CellRect(2, 3, 6, 5))
    // CUP stays unwrapped before the tmux DCS envelope.
    assertThat(place).startsWith("\u001b[4;3H\u001bPtmux;\u001b\u001b_Ga=p,")
    assertThat(place).endsWith("\u001b\u001b\\\u001b\\")

    // Multi-chunk transmit wraps each 4096-byte APC chunk individually.
    val largePixels = ByteArray(100 * 100 * 4) { (it and 0xFF).toByte() }
    val tx =
      encoder.encodeTransmit(
        imageId = 7,
        pixelWidth = 100,
        pixelHeight = 100,
        rgbaPixels = largePixels,
      )
    val chunkStarts = Regex("\u001bPtmux;\u001b\u001b_G").findAll(tx).count()
    assertThat(chunkStarts).isGreaterThan(1)
  }

  @Test
  fun kittyTextSizingEncoder_tmuxPassthroughEnabled_wrapsOsc66AndKeepsDefaultPlain() {
    val scaled =
      KittyTextSizingEncoder.encode("Hi", TextSizeSpec(scale = 2), tmuxPassthrough = true)
    assertThat(scaled).isEqualTo("\u001bPtmux;\u001b\u001b]66;s=2;Hi\u001b\u001b\\\u001b\\")

    // Explicit width path (spec.width > 0) also wraps in tmux DCS passthrough.
    val explicitWidth =
      KittyTextSizingEncoder.encode(
        "Hi",
        TextSizeSpec(scale = 1, width = 2),
        tmuxPassthrough = true,
      )
    assertThat(explicitWidth).isEqualTo("\u001bPtmux;\u001b\u001b]66;w=2;Hi\u001b\u001b\\\u001b\\")

    // Multi-chunk (> 4096 UTF-8 bytes) wraps each OSC 66 chunk individually.
    val longText = "A".repeat(KittyTextSizingEncoder.MAX_PAYLOAD_UTF8_BYTES + 10)
    val chunked =
      KittyTextSizingEncoder.encode(longText, TextSizeSpec(scale = 2), tmuxPassthrough = true)
    val dcsChunks = Regex("\u001bPtmux;\u001b\u001b]66;s=2;").findAll(chunked).count()
    assertThat(dcsChunks).isEqualTo(2)

    // Negative control: default scale returns plain text without DCS wrapping.
    val plain = KittyTextSizingEncoder.encode("Hi", TextSizeSpec.NORMAL, tmuxPassthrough = true)
    assertThat(plain).isEqualTo("Hi")

    // Negative control: tmuxPassthrough = false emits raw OSC 66.
    val raw = KittyTextSizingEncoder.encode("Hi", TextSizeSpec(scale = 2), tmuxPassthrough = false)
    assertThat(raw).isEqualTo("\u001b]66;s=2;Hi\u001b\\")
  }

  @Test
  fun kittyFrameEmitter_tmuxPassthroughEnabled_wrapsGraphicsAndOsc66NotSyncOutput() {
    val grid = CellGrid(4, 2)
    grid[0, 0] = Cell(grapheme = "A", textScale = TextScale(2f))
    val layer =
      GraphicsLayer(
        id = 1,
        zIndex = 0,
        bounds = CellRect(0, 0, 1, 1),
        pixelWidth = 1,
        pixelHeight = 1,
        rgbaPixels = byteArrayOf(0xFF.toByte(), 0, 0, 0xFF.toByte()),
        contentHash = 1L,
      )
    val frame = TerminalFrame(grid.snapshot(), listOf(layer))

    val emitter = KittyFrameEmitter(KittyFrameEmitterConfig(tmuxPassthrough = true))
    val wire = emitter.emitFull(frame)
    // Mode 2026 BSU/ESU stays unwrapped at frame boundaries.
    assertThat(wire).startsWith("\u001b[?2026h")
    assertThat(wire).endsWith("\u001b[?2026l")
    // Both OSC 66 and APC G are wrapped in tmux DCS passthrough.
    assertThat(wire).contains("\u001bPtmux;\u001b\u001b]66;s=2;A\u001b\u001b\\\u001b\\")
    assertThat(wire).contains("\u001bPtmux;\u001b\u001b_Ga=T,")
  }
}
