package codes.ingram.rcli.demos

import codes.ingram.rcli.core.events.MouseButton
import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.demos.catalog.DemoCatalog
import codes.ingram.rcli.demos.pack.BG_CANVAS
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class AnimationsAndExpressionsDemoTest {
  @Test
  fun liveClockAndWaveDemo_clockAdvancement_updatesTimeReadoutAndBrailleWaveDeterministically() {
    val bytes = DemoCatalog.default.findDemoById("animations-clock-and-wave")!!.buildDocument()
    val clock = DemoTestClock()
    val rendered = renderDemo(bytes, clock = clock)
    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(rendered.result.needsRepaint).isTrue()
    assertThat(rendered.result.nextWakeDelayMs).isEqualTo(0L)

    val text0 = rendered.frame.grid.allText()
    assertThat(text0).contains("00:00:00")
    assertThat(text0).contains("t=0.0s")
    assertThat(rendered.frame.grid.brailleCells()).isNotEmpty()

    clock.advanceByMillis(5_000L)
    val frame1 = rendered.player.renderFrame().frame.grid
    val text1 = frame1.allText()
    assertThat(text1).contains("00:00:05")
    assertThat(text1).contains("t=5.0s")
    assertThat(text1).doesNotContain("00:00:00")
    assertThat(frame1.diffFrom(rendered.frame.grid)).isNotEmpty()

    // Negative control: determinism across two fresh players at identical timestamp
    val clockA = DemoTestClock().apply { advanceByMillis(5_000L) }
    val clockB = DemoTestClock().apply { advanceByMillis(5_000L) }
    assertThat(renderDemo(bytes, clock = clockA).frame.grid)
      .isEqualTo(renderDemo(bytes, clock = clockB).frame.grid)

    // Negative control: outer margin has no Braille bleed; narrow viewport keeps readout unclipped
    val corner = frame1[0, 0]
    assertThat(corner.bg).isEqualTo(rgb(BG_CANVAS))
    assertThat(corner.grapheme.isBlank()).isTrue()

    val narrowClock = DemoTestClock().apply { advanceByMillis(5_000L) }
    val narrow =
      renderDemo(bytes, metrics = TerminalMetrics(columns = 36, rows = 12), clock = narrowClock)
    assertThat(narrow.frame.grid.allText()).contains("00:00:05")
  }

  @Test
  fun touchScrubDemo_pointerDragAndNegativeControls_updatesScrubValueAndBarProportionally() {
    val bytes = DemoCatalog.default.findDemoById("animations-touch-scrub")!!.buildDocument()
    val metrics = TerminalMetrics(columns = 80, rows = 24)
    val rendered = renderDemo(bytes, metrics = metrics)
    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(rendered.frame.grid.allText()).contains("Scrub: 35%")

    val scrubLabelRow = checkNotNull(rendered.frame.grid.findTextPosition("Scrub: 35%")).second
    val trackRow = scrubLabelRow - 4
    val leftCol = metrics.columns / 4
    val rightCol = (metrics.columns * 3) / 4

    // Negative control: dragging across non-interactive header row does not mutate scrub readout
    rendered.player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.DOWN, leftCol, 1, MouseButton.LEFT),
    )
    rendered.player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.MOVE, rightCol, 1, MouseButton.LEFT),
    )
    rendered.player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.UP, rightCol, 1, MouseButton.LEFT),
    )
    assertThat(rendered.player.renderFrame().frame.grid.allText()).contains("Scrub: 35%")

    // Drag right across scrub track -> percentage increases visibly
    val down =
      rendered.player.dispatchPointer(
        TerminalInputEvent.Pointer(PointerKind.DOWN, leftCol, trackRow, MouseButton.LEFT),
      )
    val move =
      rendered.player.dispatchPointer(
        TerminalInputEvent.Pointer(PointerKind.MOVE, rightCol, trackRow, MouseButton.LEFT),
      )
    rendered.player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.UP, rightCol, trackRow, MouseButton.LEFT),
    )
    assertThat(down || move).isTrue()
    val afterRight = rendered.player.renderFrame().frame.grid
    assertThat(afterRight.diffFrom(rendered.frame.grid)).isNotEmpty()
    val rightPct = parseScrubPercent(afterRight.allText())
    assertThat(rightPct).isGreaterThan(50)

    // Drag back left -> percentage decreases and clamps within [0, 100]
    rendered.player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.DOWN, rightCol, trackRow, MouseButton.LEFT),
    )
    rendered.player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.MOVE, leftCol, trackRow, MouseButton.LEFT),
    )
    rendered.player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.UP, leftCol, trackRow, MouseButton.LEFT),
    )
    val afterLeft = rendered.player.renderFrame().frame.grid
    val leftPct = parseScrubPercent(afterLeft.allText())
    assertThat(leftPct).isLessThan(rightPct)
    assertThat(leftPct).isAtLeast(0)
    assertThat(leftPct).isAtMost(100)
  }

  private fun parseScrubPercent(text: String): Int {
    val match = Regex("""Scrub:\s*(\d+)%""").find(text)
    return requireNotNull(match) { "Scrub percentage not found in:\n$text" }.groupValues[1].toInt()
  }

  private fun rgb(argb: Int): TerminalColor.Rgb = TerminalColor.Rgb(argb)
}
