package codes.ingram.rcli.demos

import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.demos.catalog.DemoCatalog
import codes.ingram.rcli.demos.pack.BG_CANVAS
import codes.ingram.rcli.demos.pack.LayoutsDemos
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class LayoutsAndModifiersDemoTest {
  @Test
  fun nestedDashboardDemo_wideVsNarrowViewport_scalesWeightedPanelsAndDrawsRoundedBorders() {
    val bytes = DemoCatalog.default.findDemoById("layouts-nested-dashboard")!!.buildDocument()
    val wide = renderDemo(bytes, TerminalMetrics(columns = 80, rows = 24))
    val wideNodes = parseLayoutNodes(wide.layoutTree).associateBy { it.id }
    val wideLeft = wideNodes.getValue(LayoutsDemos.DASHBOARD_LEFT_ID)
    val wideRight = wideNodes.getValue(LayoutsDemos.DASHBOARD_RIGHT_ID)
    assertThat(wideRight.w / wideLeft.w).isWithin(0.15f).of(2f)

    val gridText = wide.frame.grid.allText()
    assertThat(gridText).contains("Nested Dashboard")
    assertThat(gridText).contains("KPI: 99.9% Uptime")
    assertThat(gridText).contains("Region: us-west")
    assertThat(gridText).contains("╭")
    assertThat(gridText).contains("╯")
    assertThat(gridText).contains("┌")

    // Outer margin cell stays canvas background (negative control against card fill bleed)
    assertThat(wide.frame.grid[0, 0].bg).isEqualTo(TerminalColor.Rgb(BG_CANVAS))

    wide.player.setViewport(TerminalMetrics(columns = 36, rows = 20))
    val narrowResult = wide.player.renderFrame()
    assertThat(narrowResult.needsRepaint).isFalse()
    assertThat(narrowResult.nextWakeDelayMs).isNull()
    val narrowNodes = parseLayoutNodes(wide.player.dumpLayoutTree()).associateBy { it.id }
    val narrowLeft = narrowNodes.getValue(LayoutsDemos.DASHBOARD_LEFT_ID)
    val narrowRight = narrowNodes.getValue(LayoutsDemos.DASHBOARD_RIGHT_ID)
    assertThat(narrowRight.w / narrowLeft.w).isWithin(0.15f).of(2f)
    assertThat(wideLeft.w).isGreaterThan(narrowLeft.w)
  }

  @Test
  fun flowBadgesDemo_narrowVsWideViewport_wrapsBadgesOntoAdditionalRows() {
    val bytes = DemoCatalog.default.findDemoById("layouts-flow-badges")!!.buildDocument()
    val wide = renderDemo(bytes, TerminalMetrics(columns = 80, rows = 24))
    val wideBadgeYs =
      (0 until 6).map { idx ->
        parseLayoutNodes(wide.layoutTree).first { it.id == LayoutsDemos.FLOW_BADGE_BASE_ID + idx }.y
      }
    assertThat(wideBadgeYs.distinct()).hasSize(1)

    val narrow = renderDemo(bytes, TerminalMetrics(columns = 28, rows = 20))
    val narrowNodes = parseLayoutNodes(narrow.layoutTree).associateBy { it.id }
    val narrowBadgeYs =
      (0 until 6).map { idx -> narrowNodes.getValue(LayoutsDemos.FLOW_BADGE_BASE_ID + idx).y }
    assertThat(narrowBadgeYs.distinct().size).isAtLeast(3)
    assertThat(narrowBadgeYs.last()).isGreaterThan(narrowBadgeYs.first())
    assertThat(narrow.frame.grid.allText()).contains("Layouts")
    assertThat(narrow.frame.grid.allText()).contains("Weights")
  }

  @Test
  fun responsiveCollapsibleDemo_narrowVsWideViewport_dropsLowPriorityPillsCleanly() {
    val bytes = DemoCatalog.default.findDemoById("layouts-responsive-collapsible")!!.buildDocument()
    val wide = renderDemo(bytes, TerminalMetrics(columns = 80, rows = 24))
    val wideNodes = parseLayoutNodes(wide.layoutTree).associateBy { it.id }
    assertThat(wideNodes.getValue(LayoutsDemos.COLLAPSIBLE_P3_ID).visibility).isEqualTo("VISIBLE")
    assertThat(wideNodes.getValue(LayoutsDemos.COLLAPSIBLE_P2_ID).visibility).isEqualTo("VISIBLE")
    assertThat(wideNodes.getValue(LayoutsDemos.COLLAPSIBLE_P1_ID).visibility).isEqualTo("VISIBLE")
    val wideText = wide.frame.grid.allText()
    assertThat(wideText).contains("CORE [P3]")
    assertThat(wideText).contains("STATS [P2]")
    assertThat(wideText).contains("EXTRA [P1]")

    val narrow = renderDemo(bytes, TerminalMetrics(columns = 36, rows = 20))
    val narrowNodes = parseLayoutNodes(narrow.layoutTree).associateBy { it.id }
    assertThat(narrowNodes.getValue(LayoutsDemos.COLLAPSIBLE_P3_ID).visibility).isEqualTo("VISIBLE")
    assertThat(narrowNodes.getValue(LayoutsDemos.COLLAPSIBLE_P1_ID).visibility).isEqualTo("GONE")
    val narrowText = narrow.frame.grid.allText()
    assertThat(narrowText).contains("CORE [P3]")
    assertThat(narrowText).doesNotContain("EXTRA [P1]")
  }

  @Test
  fun bordersAndScrollDemo_scrollEventsAndNegativeControls_clipsAndShiftsScrollableItems() {
    val bytes = DemoCatalog.default.findDemoById("layouts-borders-and-scroll")!!.buildDocument()
    val metrics = TerminalMetrics(columns = 80, rows = 24)
    val initial = renderDemo(bytes, metrics)
    val initialText = initial.frame.grid.allText()
    assertThat(initialText).contains("╭")
    assertThat(initialText).contains("┌")
    assertThat(initialText).contains("┏")
    assertThat(initialText).contains("Item 01")
    // Negative control: Item 14 must be clipped outside the bounded scroll pane
    assertThat(initialText).doesNotContain("Item 14")

    val (insideCol, insideRow) = initial.frame.grid.findTextPosition("Item 01")!!
    val headerBefore = initial.frame.grid.rowText(1)

    // Negative controls: zero delta & non-scrollable header coordinate return false with no diff
    assertThat(
        initial.player.dispatchPointer(
          TerminalInputEvent.Pointer(PointerKind.SCROLL, insideCol, insideRow, scrollDeltaY = 0),
        ),
      )
      .isFalse()
    assertThat(
        initial.player.dispatchPointer(
          TerminalInputEvent.Pointer(PointerKind.SCROLL, col = 4, row = 1, scrollDeltaY = 4),
        ),
      )
      .isFalse()
    assertThat(initial.player.renderFrame().frame.grid.diffFrom(initial.frame.grid)).isEmpty()

    // Scroll down reveals lower items without corrupting the header
    assertThat(
        initial.player.dispatchPointer(
          TerminalInputEvent.Pointer(PointerKind.SCROLL, insideCol, insideRow, scrollDeltaY = 6),
        ),
      )
      .isTrue()
    val scrolledDown = initial.player.renderFrame().frame
    assertThat(scrolledDown.grid.diffFrom(initial.frame.grid)).isNotEmpty()
    assertThat(scrolledDown.grid.allText()).doesNotContain("Item 01")
    assertThat(scrolledDown.grid.allText()).contains("Item 14")
    assertThat(scrolledDown.grid.rowText(1)).isEqualTo(headerBefore)

    // Scroll back up restores the original viewport cleanly
    assertThat(
        initial.player.dispatchPointer(
          TerminalInputEvent.Pointer(PointerKind.SCROLL, insideCol, insideRow, scrollDeltaY = -6),
        ),
      )
      .isTrue()
    val restored = initial.player.renderFrame().frame
    assertThat(restored.grid).isEqualTo(initial.frame.grid)

    // Overscroll past bottom clamps cleanly without blanking final item
    assertThat(
        initial.player.dispatchPointer(
          TerminalInputEvent.Pointer(PointerKind.SCROLL, insideCol, insideRow, scrollDeltaY = 100),
        ),
      )
      .isTrue()
    val clamped = initial.player.renderFrame().frame
    assertThat(clamped.grid.allText()).contains("Item 14")
  }
}
