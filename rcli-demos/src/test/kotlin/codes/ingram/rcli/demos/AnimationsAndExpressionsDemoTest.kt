package codes.ingram.rcli.demos

import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.surface.CellGridSnapshot
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.demos.catalog.DemoCatalog
import codes.ingram.rcli.demos.pack.AnimationsDemos
import codes.ingram.rcli.demos.pack.BG_CANVAS
import codes.ingram.rcli.demos.pack.EMERALD
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

private val SCRUB_REGEX = Regex("""Scrub:\s*(\d+)%""")

class AnimationsAndExpressionsDemoTest {
  @Test
  fun liveClockAndWaveDemo_clockAdvancementAndRollover_updatesTimeReadoutAndBrailleWave() {
    val bytes = DemoCatalog.default.findDemoById("animations-clock-and-wave")!!.buildDocument()
    val clock = DemoTestClock()
    val rendered = renderDemo(bytes, clock = clock)
    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(rendered.result.needsRepaint).isTrue()
    assertThat(rendered.result.nextWakeDelayMs).isEqualTo(0L)

    val grid0 = rendered.frame.grid
    assertThat(grid0.allText()).contains("00:00:00")
    assertThat(grid0.allText()).contains("t=    0.0s")
    assertThat(grid0.allText()).doesNotContain("UTC")
    assertThat(grid0.brailleCells()).isNotEmpty()

    // +5s single-frame advance
    clock.advanceByMillis(5_000L)
    val grid5s = rendered.player.renderFrame().frame.grid
    assertThat(grid5s.allText()).contains("00:00:05")
    assertThat(grid5s.allText()).contains("t=    5.0s")
    assertThat(grid5s.allText()).doesNotContain("00:00:00")
    assertThat(grid5s.diffFrom(grid0)).isNotEmpty()

    // Non-zero HH:MM:SS and % 60 rollover (+1h 1m 5s total = 3_665_000ms)
    clock.advanceByMillis(3_660_000L)
    val gridRollover = rendered.player.renderFrame().frame.grid
    assertThat(gridRollover.allText()).contains("01:01:05")
    assertThat(gridRollover.allText()).contains("t= 3665.0s")

    // Upper 24h boundary (+23h 59m 59s total = 86_399_000ms): 5-digit elapsed unclipped on Frame 1
    clock.advanceByMillis(82_734_000L)
    val gridEndOfDay = rendered.player.renderFrame().frame.grid
    assertThat(gridEndOfDay.allText()).contains("23:59:59")
    assertThat(gridEndOfDay.allText()).contains("t=86399.0s")

    // Determinism negative control: fresh player at identical +5_000ms matches exactly
    val freshClock = DemoTestClock()
    val fresh = renderDemo(bytes, clock = freshClock)
    freshClock.advanceByMillis(5_000L)
    assertThat(fresh.player.renderFrame().frame.grid).isEqualTo(grid5s)

    // Clipping negative control: outer corner keeps BG_CANVAS with no Braille bleed
    val corner = gridEndOfDay[0, 0]
    assertThat(corner.bg).isEqualTo(argbToRgb(BG_CANVAS))
    assertThat(corner.grapheme.isBlank()).isTrue()

    // Narrow 36x12 viewport keeps HH:MM:SS and elapsed readout unclipped
    val narrowClock = DemoTestClock()
    val narrow = renderDemo(bytes, metrics = TerminalMetrics(36, 12), clock = narrowClock)
    narrowClock.advanceByMillis(3_665_000L)
    val narrowGrid = narrow.player.renderFrame().frame.grid
    assertThat(narrowGrid.allText()).contains("01:01:05")
    assertThat(narrowGrid.allText()).contains("t= 3665.0s")
    assertThat(narrowGrid.brailleCells()).isNotEmpty()
  }

  @Test
  fun touchScrubDemo_pointerDragNarrowAndNegativeControls_updatesValueAndProgressBar() {
    val bytes = DemoCatalog.default.findDemoById("animations-touch-scrub")!!.buildDocument()
    val clock = DemoTestClock()
    val rendered = renderDemo(bytes, clock = clock)
    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)

    val grid0 = rendered.frame.grid
    assertThat(parseScrubPercent(grid0)).isEqualTo(35)
    val canvasNode =
      parseLayoutNodes(rendered.layoutTree).first { it.id == AnimationsDemos.SCRUB_CANVAS_ID }
    val trackRow = (0 until grid0.rows).first { row -> countEmeraldCellsOnRow(grid0, row) > 0 }
    val leftCol = 3
    val rightCol = leftCol + (canvasNode.w / 8f).toInt() - 4
    val initialBarCount = countEmeraldCellsOnRow(grid0, trackRow)
    assertThat(initialBarCount).isGreaterThan(0)

    // Drag right to far edge -> reaches 100% unclipped on Frame 1 and grows emerald bar cells
    val downRight =
      rendered.player.dispatchPointer(
        TerminalInputEvent.Pointer(PointerKind.DOWN, leftCol, trackRow),
      )
    val moveRight =
      rendered.player.dispatchPointer(
        TerminalInputEvent.Pointer(PointerKind.MOVE, rightCol, trackRow),
      )
    val upRight =
      rendered.player.dispatchPointer(
        TerminalInputEvent.Pointer(PointerKind.UP, rightCol, trackRow),
      )
    assertThat(downRight && moveRight && upRight).isTrue()

    val afterRight = rendered.player.renderFrame().frame.grid
    assertThat(afterRight.allText()).contains("Scrub: 100%")
    val rightBarCount = countEmeraldCellsOnRow(afterRight, trackRow)
    assertThat(rightBarCount).isGreaterThan(initialBarCount)

    // Zero momentum coasting after UP
    clock.advanceByMillis(500L)
    assertThat(rendered.player.renderFrame().frame.grid.diffFrom(afterRight)).isEmpty()

    // Drag left -> decreases value within [0, 100] and shrinks emerald bar cells
    val midCol = (leftCol + rightCol) / 2
    rendered.player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.DOWN, rightCol, trackRow),
    )
    rendered.player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.MOVE, midCol, trackRow))
    rendered.player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, midCol, trackRow))
    val afterLeft = rendered.player.renderFrame().frame.grid
    val leftPct = parseScrubPercent(afterLeft)
    assertThat(leftPct).isLessThan(100)
    assertThat(leftPct).isAtLeast(0)
    val leftBarCount = countEmeraldCellsOnRow(afterLeft, trackRow)
    assertThat(leftBarCount).isLessThan(rightBarCount)

    // Negative control: dragging across non-interactive header row leaves scrub & bar unchanged
    rendered.player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, leftCol, 1))
    rendered.player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.MOVE, rightCol, 1))
    rendered.player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, rightCol, 1))
    val afterHeaderDrag = rendered.player.renderFrame().frame.grid
    assertThat(parseScrubPercent(afterHeaderDrag)).isEqualTo(leftPct)
    assertThat(countEmeraldCellsOnRow(afterHeaderDrag, trackRow)).isEqualTo(leftBarCount)

    // Narrow 36x12 viewport keeps Scrub readout visible
    val narrow = renderDemo(bytes, metrics = TerminalMetrics(36, 12))
    assertThat(narrow.frame.grid.allText()).contains("Scrub:  35%")

    // Degenerate 1x1 viewport drag produces zero crash or NaN
    val tiny = renderDemo(bytes, metrics = TerminalMetrics(1, 1))
    tiny.player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, 0, 0))
    tiny.player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.MOVE, 0, 0))
    tiny.player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, 0, 0))
    assertThat(tiny.player.renderFrame().frame.grid.allText()).doesNotContain("NaN")
  }

  private fun parseScrubPercent(grid: CellGridSnapshot): Int {
    val match =
      checkNotNull(SCRUB_REGEX.find(grid.allText())) { "Missing Scrub readout:\n${grid.allText()}" }
    return match.groupValues[1].toInt()
  }

  private fun countEmeraldCellsOnRow(grid: CellGridSnapshot, row: Int): Int {
    val emerald = argbToRgb(EMERALD)
    return (0 until grid.columns).count { col ->
      val cell = grid[col, row]
      cell.bg == emerald || cell.fg == emerald
    }
  }
}
