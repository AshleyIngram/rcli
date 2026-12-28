package codes.ingram.rcli.demos.navigation

import codes.ingram.rcli.demos.catalog.DemoNode
import java.util.Collections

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
internal class NavigationState(frames: List<NavFrame>, val isQuitRequested: Boolean = false) {
  val frames: List<NavFrame> = frames.immutableCopy()

  init {
    require(this.frames.isNotEmpty()) { "Navigation stack must not be empty" }
    require(this.frames.first() is NavFrame.Menu) { "Bottom frame must be a menu" }
    require(this.frames.dropLast(1).all { it is NavFrame.Menu }) {
      "Only the top frame may be a demo"
    }
  }

  val current: NavFrame
    get() = frames.last()

  val depth: Int
    get() = frames.size

  fun copy(
    frames: List<NavFrame> = this.frames,
    isQuitRequested: Boolean = this.isQuitRequested,
  ): NavigationState = NavigationState(frames, isQuitRequested)

  override fun equals(other: Any?): Boolean =
    this === other ||
      (other is NavigationState &&
        frames == other.frames &&
        isQuitRequested == other.isQuitRequested)

  override fun hashCode(): Int = 31 * frames.hashCode() + isQuitRequested.hashCode()

  override fun toString(): String =
    "NavigationState(frames=$frames, isQuitRequested=$isQuitRequested)"
}

/** Resolved, render-ready view of [NavigationState.current] for the menu builder or host loop. */
internal sealed interface DemoScreen {
  /** Inclusive `[root, ..., node]` path for breadcrumbs. */
  val breadcrumb: List<DemoNode>

  /** Resolved category menu screen with a validated [selectedIndex] into [category.children]. */
  class Menu(val category: DemoNode.Category, val selectedIndex: Int, breadcrumb: List<DemoNode>) :
    DemoScreen {
    override val breadcrumb: List<DemoNode> = breadcrumb.immutableCopy()

    init {
      require(selectedIndex in category.children.indices) {
        "selectedIndex $selectedIndex out of bounds for '${category.id}'"
      }
      require(this.breadcrumb.isNotEmpty() && this.breadcrumb.last().id == category.id) {
        "breadcrumb must end at category '${category.id}'"
      }
    }

    val selected: DemoNode
      get() = category.children[selectedIndex]

    fun copy(
      category: DemoNode.Category = this.category,
      selectedIndex: Int = this.selectedIndex,
      breadcrumb: List<DemoNode> = this.breadcrumb,
    ): Menu = Menu(category, selectedIndex, breadcrumb)

    override fun equals(other: Any?): Boolean =
      this === other ||
        (other is Menu &&
          category == other.category &&
          selectedIndex == other.selectedIndex &&
          breadcrumb == other.breadcrumb)

    override fun hashCode(): Int =
      31 * (31 * category.hashCode() + selectedIndex) + breadcrumb.hashCode()

    override fun toString(): String =
      "Menu(category=$category, selectedIndex=$selectedIndex, breadcrumb=$breadcrumb)"
  }

  /** Resolved fullscreen demo screen. */
  class Demo(val entry: DemoNode.DemoEntry, breadcrumb: List<DemoNode>) : DemoScreen {
    override val breadcrumb: List<DemoNode> = breadcrumb.immutableCopy()

    init {
      require(this.breadcrumb.isNotEmpty() && this.breadcrumb.last().id == entry.id) {
        "breadcrumb must end at demo '${entry.id}'"
      }
    }

    fun copy(entry: DemoNode.DemoEntry = this.entry, breadcrumb: List<DemoNode> = this.breadcrumb) =
      Demo(entry, breadcrumb)

    override fun equals(other: Any?): Boolean =
      this === other || (other is Demo && entry == other.entry && breadcrumb == other.breadcrumb)

    override fun hashCode(): Int = 31 * entry.hashCode() + breadcrumb.hashCode()

    override fun toString(): String = "Demo(entry=$entry, breadcrumb=$breadcrumb)"
  }
}

private fun <T> List<T>.immutableCopy(): List<T> = Collections.unmodifiableList(toList())
