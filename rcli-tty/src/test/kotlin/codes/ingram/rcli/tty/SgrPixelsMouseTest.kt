package codes.ingram.rcli.tty

import codes.ingram.rcli.core.events.KeyModifiers
import codes.ingram.rcli.core.events.MouseButton
import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import kotlin.test.Test

class SgrPixelsMouseTest {
  @Test
  fun probe_decrpm1016Statuses_enablesOnlyForStatus1And2() {
    for (status in listOf(1, 2)) {
      val backend =
        TestTerminalBackend(
          initialSize = TerminalSize(80, 24),
          env = mapOf("TERM" to "xterm-256color"),
        )
      backend.pushInput("\u001B[?1016;$status\$y\u001B[?62c")
      val caps = TerminalCapabilityProber(timeoutMs = 100L).probe(backend)
      assertThat(backend.writtenText()).contains("\u001B[?1016\$p")
      assertThat(caps.sgrPixelsMouse).isTrue()
    }

    for (status in listOf(0, 3, 4)) {
      val backend =
        TestTerminalBackend(
          initialSize = TerminalSize(80, 24),
          env = mapOf("TERM" to "xterm-256color"),
        )
      backend.pushInput("\u001B[?1016;$status\$y\u001B[?62c")
      val caps = TerminalCapabilityProber(timeoutMs = 100L).probe(backend)
      assertThat(caps.sgrPixelsMouse).isFalse()
    }
  }

  @Test
  fun resolveModesAndVtSequences_sgrPixelsRequirements_emits1016OrFallsBackTo1006() {
    val withPixels =
      TerminalCapabilities(sgrPixelsMouse = true, cellPixelWidth = 10, cellPixelHeight = 20)
    val modes =
      TerminalSessionVt.resolveModes(
        TerminalSessionMode.Fullscreen,
        withPixels,
        TerminalProtocolOptions(),
      )
    assertThat(modes.mouse).isTrue()
    assertThat(modes.sgrPixelsMouse).isTrue()
    val enter = TerminalSessionVt.buildEnterSequence(modes)
    val exit =
      TerminalSessionVt.buildExitSequence(
        modes,
        TerminalSessionMode.Fullscreen,
        inlineDrawnRows = 0,
        clearKittyGraphics = false,
      )
    assertThat(enter).contains("\u001B[?1000h\u001B[?1002h\u001B[?1016h")
    assertThat(enter).doesNotContain("\u001B[?1006h")
    assertThat(exit).contains("\u001B[?1016l\u001B[?1002l\u001B[?1000l")
    assertThat(exit).doesNotContain("\u001B[?1006l")

    // Negative control 1: sgrPixelsMouse=true but no cell/window pixel metrics -> falls back to
    // 1006.
    val noMetrics = TerminalCapabilities(sgrPixelsMouse = true)
    val fallbackNoMetrics =
      TerminalSessionVt.resolveModes(
        TerminalSessionMode.Fullscreen,
        noMetrics,
        TerminalProtocolOptions(),
      )
    assertThat(fallbackNoMetrics.sgrPixelsMouse).isFalse()
    assertThat(TerminalSessionVt.buildEnterSequence(fallbackNoMetrics)).contains("\u001B[?1006h")

    // Negative control 2: explicitly disabled via enableSgrPixelsMouse = false -> falls back to
    // 1006.
    val disabled =
      TerminalSessionVt.resolveModes(
        TerminalSessionMode.Fullscreen,
        withPixels,
        TerminalProtocolOptions(enableSgrPixelsMouse = false),
      )
    assertThat(disabled.sgrPixelsMouse).isFalse()
    assertThat(TerminalSessionVt.buildEnterSequence(disabled)).contains("\u001B[?1006h")
  }

  @Test
  fun feed_sgrPixelsMouseEnabled_decodesPositiveZeroAndNegativePixelCoords() {
    val parser = VtInputParser(sgrPixelsMouse = true)
    val events =
      parser.feed(
        ("\u001B[<0;0;0M" + // DOWN at (0, 0)
            "\u001B[<32;-5;123M" + // MOVE drag outside left edge at (-5, 123)
            "\u001B[<64;25;40M" + // SCROLL up at (25, 40)
            "\u001B[<4;80;90m" + // Shift+UP at (80, 90)
            "\u001B[<-1;10;10M") // malformed negative button byte -> ignored
          .toByteArray(),
      )

    assertThat(events).hasSize(4)
    assertThat(events[0])
      .isEqualTo(
        TerminalEvent.Input(
          TerminalInputEvent.Pointer(
            PointerKind.DOWN,
            col = 0,
            row = 0,
            button = MouseButton.LEFT,
            pixelX = 0f,
            pixelY = 0f,
          ),
        ),
      )
    assertThat(events[1])
      .isEqualTo(
        TerminalEvent.Input(
          TerminalInputEvent.Pointer(
            PointerKind.MOVE,
            col = 0,
            row = 0,
            button = MouseButton.LEFT,
            pixelX = -5f,
            pixelY = 123f,
          ),
        ),
      )
    assertThat(events[2])
      .isEqualTo(
        TerminalEvent.Input(
          TerminalInputEvent.Pointer(
            PointerKind.SCROLL,
            col = 0,
            row = 0,
            button = MouseButton.NONE,
            scrollDeltaY = -1,
            pixelX = 25f,
            pixelY = 40f,
          ),
        ),
      )
    assertThat(events[3])
      .isEqualTo(
        TerminalEvent.Input(
          TerminalInputEvent.Pointer(
            PointerKind.UP,
            col = 0,
            row = 0,
            button = MouseButton.LEFT,
            modifiers = KeyModifiers(shift = true),
            pixelX = 80f,
            pixelY = 90f,
          ),
        ),
      )
  }

  @Test
  fun feed_sgrPixelsMouseDisabled_decodesStandard1BasedCellsAndDropsNegativeCoords() {
    val parser = VtInputParser(sgrPixelsMouse = false)
    val events = parser.feed("\u001B[<0;12;5M\u001B[<0;-5;10M\u001B[1-A".toByteArray())
    assertThat(events)
      .containsExactly(
        TerminalEvent.Input(
          TerminalInputEvent.Pointer(
            PointerKind.DOWN,
            col = 11,
            row = 4,
            button = MouseButton.LEFT,
            pixelX = null,
            pixelY = null,
          ),
        ),
      )
  }

  @Test
  fun mapPointer_withViewportMetricsAndOrigin_translatesPixelsAndFiltersOobDownScroll() {
    val backend = TestTerminalBackend(initialSize = TerminalSize(20, 10))
    val router = InputRouter(backend)
    try {
      val metrics =
        TerminalMetrics(columns = 10, rows = 5, cellPixelWidth = 10f, cellPixelHeight = 20f)
      router.setViewportMetrics(metrics, originCol = 2, originRow = 1)

      // Origin is at pixel (20, 20); pixel (45, 70) -> local (25, 50) -> cell (2, 2).
      val inside =
        router.mapPointer(
          TerminalInputEvent.Pointer(
            PointerKind.DOWN,
            col = 0,
            row = 0,
            button = MouseButton.LEFT,
            pixelX = 45f,
            pixelY = 70f,
          ),
        )
      assertThat(inside).isNotNull()
      assertThat(inside!!.col).isEqualTo(2)
      assertThat(inside.row).isEqualTo(2)
      assertThat(inside.pixelX).isEqualTo(25f)
      assertThat(inside.pixelY).isEqualTo(50f)

      // Out-of-bounds DOWN and SCROLL (localPx = -5, or localPx = 100 == viewportW) are dropped.
      assertThat(
          router.mapPointer(
            TerminalInputEvent.Pointer(
              PointerKind.DOWN,
              col = 0,
              row = 0,
              button = MouseButton.LEFT,
              pixelX = 15f,
              pixelY = 30f,
            ),
          ),
        )
        .isNull()
      assertThat(
          router.mapPointer(
            TerminalInputEvent.Pointer(
              PointerKind.SCROLL,
              col = 0,
              row = 0,
              button = MouseButton.NONE,
              scrollDeltaY = 1,
              pixelX = 120f,
              pixelY = 30f,
            ),
          ),
        )
        .isNull()

      // Out-of-bounds MOVE is forwarded so active drags finish cleanly.
      val oobMove =
        router.mapPointer(
          TerminalInputEvent.Pointer(
            PointerKind.MOVE,
            col = 0,
            row = 0,
            button = MouseButton.LEFT,
            pixelX = 15f,
            pixelY = 10f,
          ),
        )
      assertThat(oobMove).isNotNull()
      assertThat(oobMove!!.col).isEqualTo(-1)
      assertThat(oobMove.row).isEqualTo(-1)
      assertThat(oobMove.pixelX).isEqualTo(-5f)
      assertThat(oobMove.pixelY).isEqualTo(-10f)
    } finally {
      router.close()
    }
  }

  @Test
  fun mapPointer_oobUpCancelOverflowAndSetViewportBoundsReset_handlesSafely() {
    val backend = TestTerminalBackend(initialSize = TerminalSize(20, 10))
    val router = InputRouter(backend)
    try {
      val metrics =
        TerminalMetrics(columns = 10, rows = 5, cellPixelWidth = 10f, cellPixelHeight = 20f)
      router.setViewportMetrics(metrics, originCol = 2, originRow = 1)

      val oobUp =
        router.mapPointer(
          TerminalInputEvent.Pointer(
            PointerKind.UP,
            col = 0,
            row = 0,
            button = MouseButton.LEFT,
            pixelX = -Float.MAX_VALUE,
            pixelY = -Float.MAX_VALUE,
          ),
        )
      assertThat(oobUp).isNotNull()
      assertThat(oobUp!!.pixelX!!.isFinite()).isTrue()
      assertThat(oobUp.pixelY!!.isFinite()).isTrue()

      val oobCancel =
        router.mapPointer(
          TerminalInputEvent.Pointer(
            PointerKind.CANCEL,
            col = 0,
            row = 0,
            button = MouseButton.NONE,
            pixelX = 200f,
            pixelY = 200f,
          ),
        )
      assertThat(oobCancel).isNotNull()

      // setViewportBounds clears viewportMetrics and falls back to cell-based translation.
      router.setViewportBounds(TerminalSize(10, 5), originCol = 2, originRow = 1)
      val cellMapped =
        router.mapPointer(
          TerminalInputEvent.Pointer(
            PointerKind.DOWN,
            col = 5,
            row = 3,
            button = MouseButton.LEFT,
            pixelX = 45f,
            pixelY = 70f,
          ),
        )
      assertThat(cellMapped).isNotNull()
      assertThat(cellMapped!!.col).isEqualTo(3)
      assertThat(cellMapped.row).isEqualTo(2)
      assertThat(cellMapped.pixelX).isNull()
      assertThat(cellMapped.pixelY).isNull()
    } finally {
      router.close()
    }
  }

  @Test
  fun terminalSession_probedSgrPixelsMouse_emits1016EnterAndExit() {
    val backend =
      TestTerminalBackend(
        initialSize = TerminalSize(40, 12),
        env = mapOf("TERM" to "xterm-256color"),
      )
    val caps =
      TerminalCapabilities(sgrPixelsMouse = true, cellPixelWidth = 10, cellPixelHeight = 20)
    val session =
      TerminalSession(
        backend = backend,
        config = TerminalSessionConfig(capabilities = caps),
      )
    backend.pushInput("\u001B[<0;15;25M")
    backend.pushEof()
    kotlinx.coroutines.runBlocking { session.run() }
    val wire = backend.writtenText()
    assertThat(wire).contains("\u001B[?1000h\u001B[?1002h\u001B[?1016h")
    assertThat(wire).contains("\u001B[?1016l\u001B[?1002l\u001B[?1000l")
    assertThat(wire).doesNotContain("\u001B[?1006h")
    session.close()
  }
}
