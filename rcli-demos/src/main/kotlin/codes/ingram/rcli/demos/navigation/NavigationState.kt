package codes.ingram.rcli.demos.navigation

import codes.ingram.rcli.demos.catalog.DemoNode

/** One entry of the navigation back-stack, referencing catalog nodes by stable kebab-case id. */
internal sealed interface NavFrame {
  /** Category menu with the remembered highlighted child [selectedIndex] (restored on Back). */
  data class Menu(val categoryId: String, val selectedIndex: Int = 0) : NavFrame {
    init {
      require(categoryId.isNotBlank()) { "categoryId must not be blank" }
      require(selectedIndex >= 0) { "selectedIndex must be >= 0, was $selectedIndex" }
    }
  }

  /** Fullscreen running demo leaf. */
  data class Demo(val demoId: String) : NavFrame {
    init {
      require(demoId.isNotBlank()) { "demoId must not be blank" }
    }
  }
}

/**
 * Immutable navigator state: non-empty back-stack whose bottom is the root menu and whose only
 * possible non-menu frame is the top. [isQuitRequested] is terminal.
 */
internal data class NavigationState(
  val frames: List<NavFrame>,
  val isQuitRequested: Boolean = false,
) {
  init {
    require(frames.isNotEmpty()) { "Navigation stack must not be empty" }
    require(frames.first() is NavFrame.Menu) { "Bottom frame must be a menu" }
    require(frames.dropLast(1).all { it is NavFrame.Menu }) { "Only the top frame may be a demo" }
  }

  val current: NavFrame
    get() = frames.last()

  val depth: Int
    get() = frames.size
}

/** Resolved, render-ready view of [NavigationState.current] for the menu builder or host loop. */
internal sealed interface DemoScreen {
  /** Inclusive `[root, ..., node]` path for breadcrumbs. */
  val breadcrumb: List<DemoNode>

  /** Resolved category menu screen with a validated [selectedIndex] into [category.children]. */
  data class Menu(
    val category: DemoNode.Category,
    val selectedIndex: Int,
    override val breadcrumb: List<DemoNode>,
  ) : DemoScreen {
    init {
      require(selectedIndex in category.children.indices) {
        "selectedIndex $selectedIndex out of bounds for '${category.id}'"
      }
      require(breadcrumb.isNotEmpty() && breadcrumb.last().id == category.id) {
        "breadcrumb must end at category '${category.id}'"
      }
    }

    val selected: DemoNode
      get() = category.children[selectedIndex]
  }

  /** Resolved fullscreen demo screen. */
  data class Demo(
    val entry: DemoNode.DemoEntry,
    override val breadcrumb: List<DemoNode>,
  ) : DemoScreen {
    init {
      require(breadcrumb.isNotEmpty() && breadcrumb.last().id == entry.id) {
        "breadcrumb must end at demo '${entry.id}'"
      }
    }
  }
}
