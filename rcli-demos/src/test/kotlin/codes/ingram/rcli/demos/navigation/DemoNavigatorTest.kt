package codes.ingram.rcli.demos.navigation

import codes.ingram.rcli.demos.catalog.DemoCatalog
import codes.ingram.rcli.demos.catalog.DemoNode
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class DemoNavigatorTest {
  private val catalog = syntheticCatalog()
  private val navigator = DemoNavigator(catalog)

  @Test
  fun initialState_syntheticCatalog_returnsRootMenuWithFirstChildSelected() {
    val state = navigator.initialState()
    assertThat(state.depth).isEqualTo(1)
    assertThat(state.isQuitRequested).isFalse()
    assertThat(state.current).isEqualTo(NavFrame.Menu("root", selectedIndex = 0))

    val screen = navigator.screenOf(state) as DemoScreen.Menu
    assertThat(screen.category.id).isEqualTo("root")
    assertThat(screen.selectedIndex).isEqualTo(0)
    assertThat(screen.selected.id).isEqualTo("alpha")
    assertThat(screen.breadcrumb.map { it.id }).containsExactly("root").inOrder()
  }

  @Test
  fun reduce_moveSelectionDownAndUp_updatesSelectedIndex() {
    val s0 = navigator.initialState()
    val s1 = navigator.reduce(s0, NavIntent.MoveSelection(1))
    val s2 = navigator.reduce(s1, NavIntent.MoveSelection(1))
    val s3 = navigator.reduce(s2, NavIntent.MoveSelection(-1))

    assertThat(s1.current).isEqualTo(NavFrame.Menu("root", selectedIndex = 1))
    assertThat(s2.current).isEqualTo(NavFrame.Menu("root", selectedIndex = 2))
    assertThat(s3.current).isEqualTo(NavFrame.Menu("root", selectedIndex = 1))
  }

  @Test
  fun reduce_moveSelectionUpAtFirstRow_returnsSameStateInstance() {
    val initial = navigator.initialState()
    val next = navigator.reduce(initial, NavIntent.MoveSelection(-1))
    assertThat(next).isSameInstanceAs(initial)
  }

  @Test
  fun reduce_moveSelectionDownAtLastRow_returnsSameStateInstance() {
    val atLast = navigator.reduce(navigator.initialState(), NavIntent.SelectLast)
    val next = navigator.reduce(atLast, NavIntent.MoveSelection(1))
    assertThat(next).isSameInstanceAs(atLast)
  }

  @Test
  fun reduce_moveSelectionIntMaxAndMin_clampsWithoutOverflow() {
    val initial = navigator.initialState()
    val zeroDelta = navigator.reduce(initial, NavIntent.MoveSelection(0))
    assertThat(zeroDelta).isSameInstanceAs(initial)

    val maxMoved = navigator.reduce(initial, NavIntent.MoveSelection(Int.MAX_VALUE))
    assertThat(maxMoved.current).isEqualTo(NavFrame.Menu("root", selectedIndex = 2))

    val minMoved = navigator.reduce(maxMoved, NavIntent.MoveSelection(Int.MIN_VALUE))
    assertThat(minMoved.current).isEqualTo(NavFrame.Menu("root", selectedIndex = 0))
  }

  @Test
  fun reduce_selectFirstAndSelectLast_jumpsToBoundsAndNoOpsWhenAlreadyThere() {
    val initial = navigator.initialState()
    assertThat(navigator.reduce(initial, NavIntent.SelectFirst)).isSameInstanceAs(initial)

    val last = navigator.reduce(initial, NavIntent.SelectLast)
    assertThat(last.current).isEqualTo(NavFrame.Menu("root", selectedIndex = 2))
    assertThat(navigator.reduce(last, NavIntent.SelectLast)).isSameInstanceAs(last)

    val backToFirst = navigator.reduce(last, NavIntent.SelectFirst)
    assertThat(backToFirst.current).isEqualTo(NavFrame.Menu("root", selectedIndex = 0))
  }

  @Test
  fun reduce_activateSelectedCategory_pushesMenuFrameAtIndexZero() {
    val initial = navigator.initialState()
    val next = navigator.reduce(initial, NavIntent.ActivateSelected)

    assertThat(next.frames)
      .containsExactly(NavFrame.Menu("root", selectedIndex = 0), NavFrame.Menu("alpha", 0))
      .inOrder()
  }

  @Test
  fun reduce_activateSelectedDemo_pushesDemoFrame() {
    val onBeta = navigator.reduce(navigator.initialState(), NavIntent.MoveSelection(1))
    val demoState = navigator.reduce(onBeta, NavIntent.ActivateSelected)

    assertThat(demoState.frames)
      .containsExactly(NavFrame.Menu("root", selectedIndex = 1), NavFrame.Demo("beta-demo"))
      .inOrder()
  }

  @Test
  fun reduce_backFromNestedMenuAndDemo_restoresParentSelectedIndex() {
    val onGamma = navigator.reduce(navigator.initialState(), NavIntent.SelectLast)
    val inGamma = navigator.reduce(onGamma, NavIntent.ActivateSelected)
    val inDemo = navigator.reduce(inGamma, NavIntent.ActivateSelected)

    val backToGamma = navigator.reduce(inDemo, NavIntent.Back)
    assertThat(backToGamma.frames)
      .containsExactly(NavFrame.Menu("root", selectedIndex = 2), NavFrame.Menu("gamma", 0))
      .inOrder()

    val backToRoot = navigator.reduce(backToGamma, NavIntent.Back)
    assertThat(backToRoot.frames)
      .containsExactly(NavFrame.Menu("root", selectedIndex = 2))
      .inOrder()
  }

  @Test
  fun reduce_backAtRootMenu_returnsSameStateWithoutQuitting() {
    val initial = navigator.initialState()
    val next = navigator.reduce(initial, NavIntent.Back)
    assertThat(next).isSameInstanceAs(initial)
    assertThat(next.isQuitRequested).isFalse()
  }

  @Test
  fun reduce_openDirectChild_selectsClickedRowAndPushesFrame() {
    val initial = navigator.initialState()
    val openedGamma = navigator.reduce(initial, NavIntent.Open("gamma"))
    assertThat(openedGamma.frames)
      .containsExactly(NavFrame.Menu("root", selectedIndex = 2), NavFrame.Menu("gamma", 0))
      .inOrder()

    val openedBeta = navigator.reduce(initial, NavIntent.Open("beta-demo"))
    assertThat(openedBeta.frames)
      .containsExactly(NavFrame.Menu("root", selectedIndex = 1), NavFrame.Demo("beta-demo"))
      .inOrder()
  }

  @Test
  fun reduce_openNonDirectOrUnknownChild_returnsSameStateInstance() {
    val initial = navigator.initialState()
    assertThat(navigator.reduce(initial, NavIntent.Open("alpha-one"))).isSameInstanceAs(initial)
    assertThat(navigator.reduce(initial, NavIntent.Open("deep-one"))).isSameInstanceAs(initial)
    assertThat(navigator.reduce(initial, NavIntent.Open("root"))).isSameInstanceAs(initial)
    assertThat(navigator.reduce(initial, NavIntent.Open("does-not-exist")))
      .isSameInstanceAs(initial)
    assertThat(navigator.reduce(initial, NavIntent.Open(""))).isSameInstanceAs(initial)
  }

  @Test
  fun reduce_menuIntentsWhileDemoShown_returnsSameStateInstance() {
    val demoState = navigator.reduce(navigator.initialState(), NavIntent.Open("beta-demo"))
    val ignoredIntents =
      listOf(
        NavIntent.MoveSelection(1),
        NavIntent.MoveSelection(-1),
        NavIntent.SelectFirst,
        NavIntent.SelectLast,
        NavIntent.ActivateSelected,
        NavIntent.Open("gamma"),
      )
    for (intent in ignoredIntents) {
      assertThat(navigator.reduce(demoState, intent)).isSameInstanceAs(demoState)
    }
  }

  @Test
  fun reduce_quitFromMenuOrDemo_setsQuitRequested() {
    val menuQuit = navigator.reduce(navigator.initialState(), NavIntent.Quit)
    assertThat(menuQuit.isQuitRequested).isTrue()

    val demoState = navigator.reduce(navigator.initialState(), NavIntent.Open("beta-demo"))
    val demoQuit = navigator.reduce(demoState, NavIntent.Quit)
    assertThat(demoQuit.isQuitRequested).isTrue()
    assertThat(demoQuit.current).isEqualTo(NavFrame.Demo("beta-demo"))
  }

  @Test
  fun reduce_anyIntentAfterQuit_returnsSameStateInstance() {
    val quitState = navigator.reduce(navigator.initialState(), NavIntent.Quit)
    val intents =
      listOf(
        NavIntent.MoveSelection(1),
        NavIntent.SelectFirst,
        NavIntent.SelectLast,
        NavIntent.ActivateSelected,
        NavIntent.Open("alpha"),
        NavIntent.Back,
        NavIntent.Quit,
      )
    for (intent in intents) {
      assertThat(navigator.reduce(quitState, intent)).isSameInstanceAs(quitState)
    }
  }

  @Test
  fun stateFor_nestedDemoId_buildsAncestorStackWithSelectionsPointingAtPath() {
    val state = navigator.stateFor("deep-one")
    assertThat(state).isNotNull()
    assertThat(state!!.depth).isEqualTo(4)
    assertThat(state.frames)
      .containsExactly(
        NavFrame.Menu("root", selectedIndex = 0),
        NavFrame.Menu("alpha", selectedIndex = 1),
        NavFrame.Menu("alpha-deep", selectedIndex = 0),
        NavFrame.Demo("deep-one"),
      )
      .inOrder()

    val back1 = navigator.reduce(state, NavIntent.Back)
    assertThat(back1.current).isEqualTo(NavFrame.Menu("alpha-deep", selectedIndex = 0))
    val back2 = navigator.reduce(back1, NavIntent.Back)
    assertThat(back2.current).isEqualTo(NavFrame.Menu("alpha", selectedIndex = 1))
    val back3 = navigator.reduce(back2, NavIntent.Back)
    assertThat(back3.current).isEqualTo(NavFrame.Menu("root", selectedIndex = 0))
  }

  @Test
  fun stateFor_rootAndNestedCategory_buildsMenuStackAtIndexZero() {
    assertThat(navigator.stateFor("root")).isEqualTo(navigator.initialState())

    val nestedCat = navigator.stateFor("alpha-deep")
    assertThat(nestedCat?.frames)
      .containsExactly(
        NavFrame.Menu("root", selectedIndex = 0),
        NavFrame.Menu("alpha", selectedIndex = 1),
        NavFrame.Menu("alpha-deep", selectedIndex = 0),
      )
      .inOrder()
  }

  @Test
  fun stateFor_unknownId_returnsNull() {
    assertThat(navigator.stateFor("unknown-node")).isNull()
    assertThat(navigator.stateFor("")).isNull()
  }

  @Test
  fun screenOf_nestedMenuAndDemo_resolvesNodeAndInclusiveBreadcrumb() {
    val nestedMenuState = navigator.stateFor("alpha-deep")!!
    val menuScreen = navigator.screenOf(nestedMenuState) as DemoScreen.Menu
    assertThat(menuScreen.category.id).isEqualTo("alpha-deep")
    assertThat(menuScreen.selected.id).isEqualTo("deep-one")
    assertThat(menuScreen.breadcrumb.map { it.id })
      .containsExactly("root", "alpha", "alpha-deep")
      .inOrder()

    val demoState = navigator.stateFor("deep-one")!!
    val demoScreen = navigator.screenOf(demoState) as DemoScreen.Demo
    assertThat(demoScreen.entry.id).isEqualTo("deep-one")
    assertThat(demoScreen.breadcrumb.map { it.id })
      .containsExactly("root", "alpha", "alpha-deep", "deep-one")
      .inOrder()
  }

  @Test
  fun screenOf_foreignOrOutOfBoundsState_throwsIllegalState() {
    val foreignMenu = NavigationState(listOf(NavFrame.Menu("foreign-cat", 0)))
    assertFailsWith<IllegalStateException> { navigator.screenOf(foreignMenu) }

    val outOfBoundsMenu = NavigationState(listOf(NavFrame.Menu("root", selectedIndex = 99)))
    assertFailsWith<IllegalStateException> { navigator.screenOf(outOfBoundsMenu) }

    val foreignDemo = NavigationState(listOf(NavFrame.Menu("root", 0), NavFrame.Demo("foreign")))
    assertFailsWith<IllegalStateException> { navigator.screenOf(foreignDemo) }
  }

  @Test
  fun stateFor_everyDefaultCatalogDemo_screenOfResolvesSameEntry() {
    val defaultCatalog = DemoCatalog.default
    val defaultNavigator = DemoNavigator(defaultCatalog)
    val demos = defaultCatalog.allDemos()
    assertThat(demos).isNotEmpty()

    for (demo in demos) {
      val state = defaultNavigator.stateFor(demo.id)
      assertThat(state).isNotNull()
      val screen = defaultNavigator.screenOf(state!!) as DemoScreen.Demo
      assertThat(screen.entry).isSameInstanceAs(demo)
      assertThat(screen.breadcrumb.first()).isSameInstanceAs(defaultCatalog.root)
      assertThat(screen.breadcrumb.last()).isSameInstanceAs(demo)
    }
  }

  @Test
  fun navigationState_invalidStackInvariants_throwsIllegalArgument() {
    assertFailsWith<IllegalArgumentException> { NavigationState(emptyList()) }
    assertFailsWith<IllegalArgumentException> {
      NavigationState(listOf(NavFrame.Demo("beta-demo")))
    }
    assertFailsWith<IllegalArgumentException> {
      NavigationState(
        listOf(NavFrame.Menu("root", 0), NavFrame.Demo("beta-demo"), NavFrame.Menu("alpha", 0)),
      )
    }
    assertFailsWith<IllegalArgumentException> { NavFrame.Menu("root", selectedIndex = -1) }
    assertFailsWith<IllegalArgumentException> { NavFrame.Menu("   ", selectedIndex = 0) }
    assertFailsWith<IllegalArgumentException> { NavFrame.Demo("") }
  }

  @Test
  fun navigationState_mutatingCallerList_doesNotViolateInvariants() {
    val callerFrames = mutableListOf<NavFrame>(NavFrame.Menu("root", 0))
    val state = NavigationState(callerFrames)

    callerFrames.clear()
    callerFrames.add(NavFrame.Demo("beta-demo"))
    callerFrames.add(NavFrame.Menu("alpha", 0))

    assertThat(state.frames).containsExactly(NavFrame.Menu("root", 0)).inOrder()
    assertThat(state.current).isEqualTo(NavFrame.Menu("root", 0))
    assertThat((navigator.screenOf(state) as DemoScreen.Menu).category.id).isEqualTo("root")

    val copiedFrames = mutableListOf<NavFrame>(NavFrame.Menu("root", 1), NavFrame.Demo("beta-demo"))
    val copied = state.copy(frames = copiedFrames)
    copiedFrames.clear()
    assertThat(copied.frames)
      .containsExactly(NavFrame.Menu("root", 1), NavFrame.Demo("beta-demo"))
      .inOrder()

    @Suppress("UNCHECKED_CAST")
    assertFailsWith<UnsupportedOperationException> {
      (state.frames as MutableList<NavFrame>).clear()
    }
  }

  @Test
  fun demoScreen_mutatingCallerBreadcrumb_doesNotAffectBreadcrumb() {
    val menuBreadcrumb = mutableListOf<DemoNode>(catalog.root)
    val menuScreen = DemoScreen.Menu(catalog.root, selectedIndex = 0, breadcrumb = menuBreadcrumb)
    menuBreadcrumb.clear()
    assertThat(menuScreen.breadcrumb).containsExactly(catalog.root).inOrder()

    val copiedMenuBreadcrumb = mutableListOf<DemoNode>(catalog.root)
    val copiedMenu = menuScreen.copy(breadcrumb = copiedMenuBreadcrumb)
    copiedMenuBreadcrumb.clear()
    assertThat(copiedMenu.breadcrumb).containsExactly(catalog.root).inOrder()

    @Suppress("UNCHECKED_CAST")
    assertFailsWith<UnsupportedOperationException> {
      (menuScreen.breadcrumb as MutableList<DemoNode>).clear()
    }

    val betaDemo = catalog.findDemoById("beta-demo")!!
    val demoBreadcrumb = mutableListOf<DemoNode>(catalog.root, betaDemo)
    val demoScreen = DemoScreen.Demo(betaDemo, breadcrumb = demoBreadcrumb)
    demoBreadcrumb.clear()
    assertThat(demoScreen.breadcrumb).containsExactly(catalog.root, betaDemo).inOrder()

    val copiedDemoBreadcrumb = mutableListOf<DemoNode>(catalog.root, betaDemo)
    val copiedDemo = demoScreen.copy(breadcrumb = copiedDemoBreadcrumb)
    copiedDemoBreadcrumb.clear()
    assertThat(copiedDemo.breadcrumb).containsExactly(catalog.root, betaDemo).inOrder()

    @Suppress("UNCHECKED_CAST")
    assertFailsWith<UnsupportedOperationException> {
      (demoScreen.breadcrumb as MutableList<DemoNode>).clear()
    }
  }

  private fun syntheticCatalog(): DemoCatalog {
    val deepOne = leaf("deep-one")
    val alphaDeep = DemoNode.Category("alpha-deep", "Alpha Deep", "Deep category", listOf(deepOne))
    val alpha =
      DemoNode.Category("alpha", "Alpha", "Alpha category", listOf(leaf("alpha-one"), alphaDeep))
    val gamma = DemoNode.Category("gamma", "Gamma", "Gamma category", listOf(leaf("gamma-one")))
    val root =
      DemoNode.Category("root", "Root", "Synthetic root", listOf(alpha, leaf("beta-demo"), gamma))
    return DemoCatalog(root)
  }

  private fun leaf(id: String): DemoNode.DemoEntry =
    DemoNode.DemoEntry(id, "Title $id", "Description $id") {
      throw AssertionError("DemoNavigator must not invoke buildDocument() for '$id'")
    }
}
