package codes.ingram.rcli.demos.menu

import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.demos.allText
import codes.ingram.rcli.demos.argbToRgb
import codes.ingram.rcli.demos.catalog.DemoCatalog
import codes.ingram.rcli.demos.clickCell
import codes.ingram.rcli.demos.clickText
import codes.ingram.rcli.demos.findTextPosition
import codes.ingram.rcli.demos.navigation.DemoMenuActions
import codes.ingram.rcli.demos.navigation.DemoNavigator
import codes.ingram.rcli.demos.navigation.DemoScreen
import codes.ingram.rcli.demos.navigation.NavIntent
import codes.ingram.rcli.demos.pressKey
import codes.ingram.rcli.demos.renderDemo
import codes.ingram.rcli.demos.rowText
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class DemoMenuDocumentBuilderTest {
  private val catalog = DemoCatalog.default
  private val navigator = DemoNavigator(catalog)

  @Test
  fun visibleRowRange_itemsFitWithinMaxVisible_returnsFullRange() {
    assertThat(
        DemoMenuDocumentBuilder.visibleRowRange(itemCount = 8, selectedIndex = 0, maxVisible = 18),
      )
      .isEqualTo(0..7)
    assertThat(
        DemoMenuDocumentBuilder.visibleRowRange(itemCount = 8, selectedIndex = 7, maxVisible = 18),
      )
      .isEqualTo(0..7)
    assertThat(
        DemoMenuDocumentBuilder.visibleRowRange(itemCount = 8, selectedIndex = 3, maxVisible = 8),
      )
      .isEqualTo(0..7)
  }

  @Test
  fun visibleRowRange_selectionMovesThroughOverflowList_alwaysContainsSelectedAndClampsEdges() {
    assertThat(
        DemoMenuDocumentBuilder.visibleRowRange(itemCount = 8, selectedIndex = 0, maxVisible = 6),
      )
      .isEqualTo(0..5)
    assertThat(
        DemoMenuDocumentBuilder.visibleRowRange(itemCount = 8, selectedIndex = 4, maxVisible = 6),
      )
      .isEqualTo(1..6)
    assertThat(
        DemoMenuDocumentBuilder.visibleRowRange(itemCount = 8, selectedIndex = 7, maxVisible = 6),
      )
      .isEqualTo(2..7)

    for (selected in 0 until 25) {
      val range =
        DemoMenuDocumentBuilder.visibleRowRange(
          itemCount = 25,
          selectedIndex = selected,
          maxVisible = 18,
        )
      assertThat(range.count()).isEqualTo(18)
      assertThat(selected in range).isTrue()
      assertThat(range.first).isAtLeast(0)
      assertThat(range.last).isLessThan(25)
    }

    for (selected in 0 until 8) {
      val single =
        DemoMenuDocumentBuilder.visibleRowRange(
          itemCount = 8,
          selectedIndex = selected,
          maxVisible = 1,
        )
      assertThat(single).isEqualTo(selected..selected)
    }
  }

  @Test
  fun visibleRowRange_invalidInputs_throwsIllegalArgument() {
    assertThrows(IllegalArgumentException::class.java) {
      DemoMenuDocumentBuilder.visibleRowRange(itemCount = 0, selectedIndex = 0, maxVisible = 5)
    }
    assertThrows(IllegalArgumentException::class.java) {
      DemoMenuDocumentBuilder.visibleRowRange(itemCount = 5, selectedIndex = -1, maxVisible = 5)
    }
    assertThrows(IllegalArgumentException::class.java) {
      DemoMenuDocumentBuilder.visibleRowRange(itemCount = 5, selectedIndex = 5, maxVisible = 5)
    }
    assertThrows(IllegalArgumentException::class.java) {
      DemoMenuDocumentBuilder.visibleRowRange(itemCount = 5, selectedIndex = 0, maxVisible = 0)
    }
    val rootScreen = navigator.screenOf(navigator.initialState()) as DemoScreen.Menu
    assertThrows(IllegalArgumentException::class.java) {
      DemoMenuDocumentBuilder.build(rootScreen, viewportRows = 0)
    }
  }

  @Test
  fun build_rootMenuAt80x24_rendersBreadcrumbAllCategoriesBadgesDescriptionAndFooterWithoutBack() {
    val rootScreen = navigator.screenOf(navigator.initialState()) as DemoScreen.Menu
    val bytes = DemoMenuDocumentBuilder.build(rootScreen, viewportRows = 24)
    val rendered = renderDemo(bytes, TerminalMetrics(columns = 80, rows = 24), TerminalTheme.DARK)
    val grid = rendered.frame.grid
    val text = grid.allText()

    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(grid.rowText(0)).contains("rcli Demos")
    assertThat(grid.rowText(0)).contains("1/8")

    for (category in catalog.root.children) {
      assertThat(text).contains(category.title)
    }
    assertThat(text).contains("[DIR ")
    assertThat(text).contains("▶ Layouts & Modifiers")

    val selectedPos = checkNotNull(grid.findTextPosition("▶ Layouts & Modifiers"))
    assertThat(grid[selectedPos.first, selectedPos.second].bg)
      .isEqualTo(argbToRgb(DemoMenuDocumentBuilder.DARK_SELECTED_BG))

    // Negative control: unselected row must not use the selected background color.
    val unselectedPos = checkNotNull(grid.findTextPosition("Text & Typography"))
    assertThat(grid[unselectedPos.first, unselectedPos.second].bg)
      .isNotEqualTo(argbToRgb(DemoMenuDocumentBuilder.DARK_SELECTED_BG))

    // Description pane displays the selected node's headline and description.
    assertThat(text).contains("${rootScreen.selected.title} (")
    assertThat(text).contains(rootScreen.selected.description)

    // Footer includes Quit and omits Back at the root level (negative control).
    val footerRow = grid.rowText(23)
    assertThat(footerRow).contains("[ Quit ]")
    assertThat(footerRow).doesNotContain("[ Back ]")
  }

  @Test
  fun build_nestedCategoryMenu_rendersFullBreadcrumbBackButtonAndCategoryVsDemoBadges() {
    val adaptiveState = checkNotNull(navigator.stateFor("layouts-adaptive"))
    val adaptiveScreen = navigator.screenOf(adaptiveState) as DemoScreen.Menu
    val adaptiveRendered =
      renderDemo(
        DemoMenuDocumentBuilder.build(adaptiveScreen, viewportRows = 24),
        TerminalMetrics(columns = 80, rows = 24),
        TerminalTheme.DARK,
      )
    val adaptiveGrid = adaptiveRendered.frame.grid
    val adaptiveText = adaptiveGrid.allText()

    assertThat(adaptiveRendered.report.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(adaptiveGrid.rowText(0))
      .contains("rcli Demos > Layouts & Modifiers > Adaptive & Modifiers")
    assertThat(adaptiveText).contains("[DEMO]")
    assertThat(adaptiveGrid.rowText(23)).contains("[ Back ]")
    assertThat(adaptiveGrid.rowText(23)).contains("[ Quit ]")

    // Layouts category mixes DemoEntry leaves and the nested Adaptive & Modifiers sub-category.
    val layoutsState = checkNotNull(navigator.stateFor("layouts"))
    val layoutsScreen = navigator.screenOf(layoutsState) as DemoScreen.Menu
    val layoutsText =
      renderDemo(
          DemoMenuDocumentBuilder.build(layoutsScreen, viewportRows = 24),
          TerminalMetrics(columns = 80, rows = 24),
          TerminalTheme.DARK,
        )
        .frame
        .grid
        .allText()
    assertThat(layoutsText).contains("[DEMO]")
    assertThat(layoutsText).contains("[DIR 2]")
  }

  @Test
  fun build_clickRowBackQuitAndMargin_emitsExactDemoMenuActionsAndReducesNavigatorState() {
    val rootState = navigator.initialState()
    val rootScreen = navigator.screenOf(rootState) as DemoScreen.Menu
    val rootActions = mutableListOf<HostActionEvent>()
    val rootRendered =
      renderDemo(
        DemoMenuDocumentBuilder.build(rootScreen, viewportRows = 24),
        TerminalMetrics(columns = 80, rows = 24),
        TerminalTheme.DARK,
        onHostAction = { rootActions.add(it) },
      )

    // Negative control: clicking the outer margin emits nothing and returns false.
    assertThat(rootRendered.player.clickCell(0, 0)).isFalse()
    assertThat(rootActions).isEmpty()

    // Negative control: Tab does not move RC focus or mutate selection because rows are
    // non-focusable.
    val beforeTab = rootRendered.frame.grid
    assertThat(rootRendered.player.pressKey(KeyCode.Tab)).isFalse()
    assertThat(rootRendered.player.renderFrame().frame.grid).isEqualTo(beforeTab)
    assertThat(rootActions).isEmpty()

    // Clicking a category row emits open("layouts") and reduces cleanly into the nested menu.
    assertThat(rootRendered.player.clickText(beforeTab, "Layouts & Modifiers")).isTrue()
    assertThat(rootActions)
      .containsExactly(HostActionEvent.NamedAction(DemoMenuActions.open("layouts"), null))
    val openIntent = checkNotNull(DemoMenuActions.intentFor(rootActions.single()))
    assertThat(openIntent).isEqualTo(NavIntent.Open("layouts"))

    val nestedState = navigator.reduce(rootState, openIntent)
    assertThat(nestedState.depth).isEqualTo(2)
    val nestedScreen = navigator.screenOf(nestedState) as DemoScreen.Menu

    // Clicking [ Back ] in the nested menu emits BACK and pops back to root.
    val nestedActions = mutableListOf<HostActionEvent>()
    val nestedRendered =
      renderDemo(
        DemoMenuDocumentBuilder.build(nestedScreen, viewportRows = 24),
        TerminalMetrics(columns = 80, rows = 24),
        TerminalTheme.DARK,
        onHostAction = { nestedActions.add(it) },
      )
    assertThat(nestedRendered.player.clickText(nestedRendered.frame.grid, "[ Back ]")).isTrue()
    assertThat(nestedActions)
      .containsExactly(HostActionEvent.NamedAction(DemoMenuActions.BACK, null))
    val backIntent = checkNotNull(DemoMenuActions.intentFor(nestedActions.single()))
    val poppedState = navigator.reduce(nestedState, backIntent)
    assertThat(poppedState.depth).isEqualTo(1)

    // Clicking [ Quit ] emits QUIT and sets isQuitRequested.
    nestedActions.clear()
    assertThat(nestedRendered.player.clickText(nestedRendered.frame.grid, "[ Quit ]")).isTrue()
    assertThat(nestedActions)
      .containsExactly(HostActionEvent.NamedAction(DemoMenuActions.QUIT, null))
    val quitIntent = checkNotNull(DemoMenuActions.intentFor(nestedActions.single()))
    val quitState = navigator.reduce(poppedState, quitIntent)
    assertThat(quitState.isQuitRequested).isTrue()
  }

  @Test
  fun build_selectedIndexOverflowOn36x12And40x14_keepsSelectedRowVisibleAndClickable() {
    val lastState = navigator.reduce(navigator.initialState(), NavIntent.SelectLast)
    val lastScreen = navigator.screenOf(lastState) as DemoScreen.Menu
    assertThat(lastScreen.selectedIndex).isEqualTo(7)

    // At 40x14 (8 visible rows), all 8 root categories fit with Showcase selected and clickable.
    val actions40 = mutableListOf<HostActionEvent>()
    val rendered40 =
      renderDemo(
        DemoMenuDocumentBuilder.build(lastScreen, viewportRows = 14),
        TerminalMetrics(columns = 40, rows = 14),
        TerminalTheme.DARK,
        onHostAction = { actions40.add(it) },
      )
    val grid40 = rendered40.frame.grid
    assertThat(grid40.rowText(0)).contains("8/8")
    assertThat(grid40.rowText(0)).doesNotContain("▲")
    val showcasePos40 = checkNotNull(grid40.findTextPosition("▶ Showcase"))
    assertThat(grid40[showcasePos40.first, showcasePos40.second].bg)
      .isEqualTo(argbToRgb(DemoMenuDocumentBuilder.DARK_SELECTED_BG))
    assertThat(rendered40.player.clickText(grid40, "Showcase")).isTrue()
    assertThat(actions40)
      .containsExactly(HostActionEvent.NamedAction(DemoMenuActions.open("showcase"), null))

    // At 36x12 (6 visible rows), windowing shifts to 2..7 with ▲ overflow indicator.
    val actions36 = mutableListOf<HostActionEvent>()
    val rendered36 =
      renderDemo(
        DemoMenuDocumentBuilder.build(lastScreen, viewportRows = 12),
        TerminalMetrics(columns = 36, rows = 12),
        TerminalTheme.DARK,
        onHostAction = { actions36.add(it) },
      )
    val grid36 = rendered36.frame.grid
    assertThat(grid36.rowText(0)).contains("8/8 ▲")
    assertThat(grid36.allText()).doesNotContain("Layouts & Modifiers")
    val showcasePos36 = checkNotNull(grid36.findTextPosition("▶ Showcase"))
    assertThat(grid36[showcasePos36.first, showcasePos36.second].bg)
      .isEqualTo(argbToRgb(DemoMenuDocumentBuilder.DARK_SELECTED_BG))

    assertThat(rendered36.player.clickText(grid36, "Showcase")).isTrue()
    assertThat(rendered36.player.clickText(grid36, "[ Quit ]")).isTrue()
    assertThat(actions36)
      .containsExactly(
        HostActionEvent.NamedAction(DemoMenuActions.open("showcase"), null),
        HostActionEvent.NamedAction(DemoMenuActions.QUIT, null),
      )
      .inOrder()
  }

  @Test
  fun build_default80x24DocRenderedOn36x12_clipsInsideListBorderWithoutCorruptingFooter() {
    val rootScreen = navigator.screenOf(navigator.initialState()) as DemoScreen.Menu
    val defaultBytes = DemoMenuDocumentBuilder.build(rootScreen)
    val actions = mutableListOf<HostActionEvent>()
    val rendered =
      renderDemo(
        defaultBytes,
        TerminalMetrics(columns = 36, rows = 12),
        TerminalTheme.DARK,
        onHostAction = { actions.add(it) },
      )
    val grid = rendered.frame.grid

    // Header, description pane, and footer stay strictly intact on their dedicated rows.
    assertThat(grid.rowText(0)).contains("rcli Demos")
    assertThat(grid.rowText(9)).contains(rootScreen.selected.title)
    assertThat(grid.rowText(10)).contains(rootScreen.selected.description)
    assertThat(grid.rowText(11)).contains("[ Quit ]")

    // Overflowed items (row 7 = Showcase) are clipped inside the list border rather than bleeding.
    assertThat(grid.allText()).doesNotContain("Showcase")
    assertThat(rendered.player.clickText(grid, "[ Quit ]")).isTrue()
    assertThat(actions).containsExactly(HostActionEvent.NamedAction(DemoMenuActions.QUIT, null))
  }

  @Test
  fun build_themeHotSwapDarkToLight_updatesCanvasAndSelectedRowColorsOnFrameOne() {
    val rootScreen = navigator.screenOf(navigator.initialState()) as DemoScreen.Menu
    val bytes = DemoMenuDocumentBuilder.build(rootScreen, viewportRows = 24)
    val rendered = renderDemo(bytes, TerminalMetrics(columns = 80, rows = 24), TerminalTheme.DARK)
    val darkGrid = rendered.frame.grid

    val darkSelectedPos = checkNotNull(darkGrid.findTextPosition("▶ Layouts & Modifiers"))
    assertThat(darkGrid[0, 0].bg).isEqualTo(argbToRgb(DemoMenuDocumentBuilder.DARK_CANVAS_BG))
    assertThat(darkGrid[darkSelectedPos.first, darkSelectedPos.second].bg)
      .isEqualTo(argbToRgb(DemoMenuDocumentBuilder.DARK_SELECTED_BG))

    // Frame-1 hot-swap to LIGHT without reloading the document.
    rendered.player.setTheme(TerminalTheme.LIGHT)
    val lightGrid = rendered.player.renderFrame().frame.grid
    val lightSelectedPos = checkNotNull(lightGrid.findTextPosition("▶ Layouts & Modifiers"))
    assertThat(lightGrid[0, 0].bg).isEqualTo(argbToRgb(DemoMenuDocumentBuilder.LIGHT_CANVAS_BG))
    assertThat(lightGrid[lightSelectedPos.first, lightSelectedPos.second].bg)
      .isEqualTo(argbToRgb(DemoMenuDocumentBuilder.LIGHT_SELECTED_BG))

    // Round-trip back to DARK reproduces the exact initial grid on Frame 1.
    rendered.player.setTheme(TerminalTheme.DARK)
    val restoredDark = rendered.player.renderFrame().frame.grid
    assertThat(restoredDark).isEqualTo(darkGrid)
  }

  @Test
  fun build_retinaCellMetrics_rendersAllCategoriesOnDistinctRowsWithoutOverlapping() {
    val rootScreen = navigator.screenOf(navigator.initialState()) as DemoScreen.Menu
    val bytes = DemoMenuDocumentBuilder.build(rootScreen, viewportRows = 24)
    val retinaMetrics =
      TerminalMetrics(columns = 80, rows = 24, cellPixelWidth = 18f, cellPixelHeight = 36f)
    val rendered = renderDemo(bytes, retinaMetrics, TerminalTheme.DARK)
    val grid = rendered.frame.grid

    assertThat(rendered.report.unsupportedOpcodeCount).isEqualTo(0)
    assertThat(grid.rowText(0)).contains("rcli Demos")
    assertThat(grid.rowText(21)).contains(rootScreen.selected.title)
    assertThat(grid.rowText(22)).contains(rootScreen.selected.description)
    assertThat(grid.rowText(23)).contains("[ Quit ]")

    val rows =
      catalog.root.children.map { category ->
        val pos =
          checkNotNull(grid.findTextPosition(category.title)) {
            "Missing category '${category.title}' at Retina metrics:\n${grid.allText()}"
          }
        pos.second
      }
    assertThat(rows.distinct()).hasSize(catalog.root.children.size)
    assertThat(rows).isInStrictOrder()
  }

  @Test
  fun build_viewportDensityChangesFrom1xToRetina_rescalesRowsWithoutRebuildingDocument() {
    val rootScreen = navigator.screenOf(navigator.initialState()) as DemoScreen.Menu
    val bytes = DemoMenuDocumentBuilder.build(rootScreen, viewportRows = 24)
    val rendered = renderDemo(bytes, TerminalMetrics(columns = 80, rows = 24), TerminalTheme.DARK)

    val retinaMetrics =
      TerminalMetrics(columns = 80, rows = 24, cellPixelWidth = 16f, cellPixelHeight = 32f)
    rendered.player.setViewport(retinaMetrics)
    // First render updates density-driven layout variables; second render paints the settled
    // layout.
    rendered.player.renderFrame()
    val retinaGrid = rendered.player.renderFrame().frame.grid

    for ((index, category) in catalog.root.children.withIndex()) {
      val pos =
        checkNotNull(retinaGrid.findTextPosition(category.title)) {
          "Missing category '${category.title}' after switching to 2x Retina"
        }
      assertThat(pos.second).isEqualTo(2 + index)
    }
  }
}
