package codes.ingram.rcli.demos

import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.demos.catalog.DemoCatalog
import codes.ingram.rcli.demos.pack.AMBER
import codes.ingram.rcli.demos.pack.CYAN
import codes.ingram.rcli.demos.pack.EMERALD
import codes.ingram.rcli.demos.pack.POINTER_PAD_CANVAS_ID
import com.google.common.truth.Truth.assertThat
import kotlin.math.roundToInt
import org.junit.jupiter.api.Test

class PointerPadDemoTest {
  @Test
  fun pointerPadDemo_subCellPointerDrag_updatesReticleAndIgnoresInactiveMoves() {
    val bytes = DemoCatalog.default.findDemoById("interactivity-pointer-pad")!!.buildDocument()
    val rendered = renderDemo(bytes)
    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)

    val padNode = parseLayoutNodes(rendered.layoutTree).first { it.id == POINTER_PAD_CANVAS_ID }
    val initX = (padNode.w * 0.5f).roundToInt()
    val initY = (padNode.h * 0.5f).roundToInt()
    val grid0 = rendered.frame.grid
    assertThat(grid0.findTextPosition(formatReadout(initX, initY))).isNotNull()
    val braille0 = grid0.brailleCells()
    assertThat(braille0.map { it.third.fg })
      .containsAtLeast(argbToRgb(CYAN), argbToRgb(EMERALD), argbToRgb(AMBER))

    // Negative control 1: MOVE without an active DOWN leaves readout and reticle unchanged.
    rendered.player.dispatchPointer(
      TerminalInputEvent.Pointer(
        PointerKind.MOVE,
        col = 30,
        row = 10,
        pixelX = 240f,
        pixelY = 160f,
      ),
    )
    assertThat(rendered.player.renderFrame().frame.grid.diffFrom(grid0)).isEmpty()

    // Negative control 2: dragging outside the pad (header row 1) leaves pad unchanged.
    rendered.player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.DOWN, col = 10, row = 1, pixelX = 80f, pixelY = 16f),
    )
    rendered.player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.MOVE, col = 25, row = 1, pixelX = 200f, pixelY = 16f),
    )
    rendered.player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.UP, col = 25, row = 1, pixelX = 200f, pixelY = 16f),
    )
    assertThat(rendered.player.renderFrame().frame.grid.diffFrom(grid0)).isEmpty()

    // SGR-Pixels sub-cell DOWN + MOVE updates both readout and Braille reticle positions.
    rendered.player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.DOWN, col = 15, row = 6, pixelX = 123f, pixelY = 100f),
    )
    rendered.player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.MOVE, col = 27, row = 9, pixelX = 217f, pixelY = 149f),
    )
    val movedGrid = rendered.player.renderFrame().frame.grid
    assertThat(movedGrid.findTextPosition(formatReadout(initX + 94, initY + 49))).isNotNull()
    assertThat(movedGrid.brailleCells()).isNotEqualTo(braille0)

    // Sub-cell +4px delta within the same (col=27, row=9) cell updates pixel readout accurately.
    rendered.player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.MOVE, col = 27, row = 9, pixelX = 221f, pixelY = 153f),
    )
    val subCellGrid = rendered.player.renderFrame().frame.grid
    assertThat(subCellGrid.findTextPosition(formatReadout(initX + 98, initY + 53))).isNotNull()

    // Negative control 3: MOVE after UP does not alter coordinates.
    rendered.player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.UP, col = 27, row = 9, pixelX = 221f, pixelY = 153f),
    )
    rendered.player.dispatchPointer(
      TerminalInputEvent.Pointer(
        PointerKind.MOVE,
        col = 20,
        row = 10,
        pixelX = 160f,
        pixelY = 160f,
      ),
    )
    assertThat(rendered.player.renderFrame().frame.grid.diffFrom(subCellGrid)).isEmpty()
  }

  @Test
  fun pointerPadDemo_outOfBoundsDrag_clampsToCanvasRange() {
    val bytes = DemoCatalog.default.findDemoById("interactivity-pointer-pad")!!.buildDocument()
    val rendered = renderDemo(bytes)
    val padNode = parseLayoutNodes(rendered.layoutTree).first { it.id == POINTER_PAD_CANVAS_ID }

    rendered.player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.DOWN, col = 15, row = 6, pixelX = 120f, pixelY = 96f),
    )
    // Upper clamp: far past right/bottom clamps cleanly to canvas width/height.
    rendered.player.dispatchPointer(
      TerminalInputEvent.Pointer(
        PointerKind.MOVE,
        col = 79,
        row = 23,
        pixelX = 9000f,
        pixelY = 9000f,
      ),
    )
    val maxGrid = rendered.player.renderFrame().frame.grid
    assertThat(
        maxGrid.findTextPosition(formatReadout(padNode.w.roundToInt(), padNode.h.roundToInt())),
      )
      .isNotNull()

    // Lower clamp: far negative clamps cleanly to 0px without negatives or NaN.
    rendered.player.dispatchPointer(
      TerminalInputEvent.Pointer(
        PointerKind.MOVE,
        col = 0,
        row = 0,
        pixelX = -5000f,
        pixelY = -5000f,
      ),
    )
    val minGrid = rendered.player.renderFrame().frame.grid
    assertThat(minGrid.findTextPosition(formatReadout(0, 0))).isNotNull()
  }

  @Test
  fun pointerPadDemo_narrowAndDegenerateViewports_rendersCenteredReticleWithoutNan() {
    val bytes = DemoCatalog.default.findDemoById("interactivity-pointer-pad")!!.buildDocument()

    for (metrics in listOf(TerminalMetrics(columns = 40, rows = 16), TerminalMetrics(36, 12))) {
      val rendered = renderDemo(bytes, metrics = metrics)
      assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)
      val padNode = parseLayoutNodes(rendered.layoutTree).first { it.id == POINTER_PAD_CANVAS_ID }
      val expected = formatReadout((padNode.w * 0.5f).roundToInt(), (padNode.h * 0.5f).roundToInt())
      assertThat(rendered.frame.grid.findTextPosition(expected)).isNotNull()
      assertThat(rendered.frame.grid.brailleCells()).isNotEmpty()
    }

    // Degenerate 1x1 viewport drag stays safe with no crash or NaN output.
    val tiny = renderDemo(bytes, metrics = TerminalMetrics(columns = 1, rows = 1))
    tiny.player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 0, row = 0))
    tiny.player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.MOVE, col = 0, row = 0))
    tiny.player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 0, row = 0))
    val tinyGrid = tiny.player.renderFrame().frame.grid
    assertThat(tinyGrid.findTextPosition("NaN")).isNull()
  }

  private fun formatReadout(x: Int, y: Int): String = "X:%4dpx  Y:%4dpx".format(x, y)
}
