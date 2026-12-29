package codes.ingram.rcli.demos.navigation

import codes.ingram.rcli.demos.catalog.DemoCatalog
import codes.ingram.rcli.demos.catalog.DemoNode

/** Pure back-stack state machine over [catalog]; never touches terminals, players, or I/O. */
internal class DemoNavigator(private val catalog: DemoCatalog) {

  /** Root menu with the first child highlighted. */
  fun initialState(): NavigationState =
    NavigationState(frames = listOf(NavFrame.Menu(categoryId = catalog.root.id, selectedIndex = 0)))

  /**
   * Deep-link state for `--demo <id>`: builds the full category stack from
   * [DemoCatalog.breadcrumbPathTo] with each ancestor menu's `selectedIndex` pointing at the next
   * path element, topped by [NavFrame.Demo] for a leaf or [NavFrame.Menu] for a category. Returns
   * `null` for unknown ids.
   */
  fun stateFor(nodeId: String): NavigationState? {
    val path = catalog.breadcrumbPathTo(nodeId) ?: return null
    val frames = buildList {
      for (index in 0 until path.lastIndex) {
        val parent = path[index] as DemoNode.Category
        val nextChild = path[index + 1]
        val childIndex = parent.children.indexOfFirst { it.id == nextChild.id }
        check(childIndex >= 0) {
          "Path child '${nextChild.id}' not found under '${parent.id}'"
        }
        add(NavFrame.Menu(categoryId = parent.id, selectedIndex = childIndex))
      }
      add(frameFor(path.last()))
    }
    return NavigationState(frames = frames)
  }

  /**
   * Transitions [state] by [intent]. Returns [state] itself (same instance) when [intent] is a
   * no-op so callers can skip document rebuilds via reference inequality (`next !== state`).
   */
  fun reduce(state: NavigationState, intent: NavIntent): NavigationState {
    if (state.isQuitRequested) return state
    return when (intent) {
      NavIntent.Quit -> state.copy(isQuitRequested = true)
      NavIntent.Back -> reduceBack(state)
      is NavIntent.MoveSelection -> reduceMove(state, intent.delta)
      NavIntent.SelectFirst -> reduceSelectIndex(state, 0)
      NavIntent.SelectLast -> reduceSelectLast(state)
      NavIntent.ActivateSelected -> reduceActivateSelected(state)
      is NavIntent.Open -> reduceOpen(state, intent.nodeId)
    }
  }

  /**
   * Resolves [state]'s top frame against [catalog]. Throws [IllegalStateException] if the frame
   * references ids foreign to [catalog] or an out-of-bounds `selectedIndex`.
   */
  fun screenOf(state: NavigationState): DemoScreen =
    when (val top = state.current) {
      is NavFrame.Menu -> {
        val category = requireCategory(top.categoryId)
        check(top.selectedIndex in category.children.indices) {
          "selectedIndex ${top.selectedIndex} out of bounds for '${category.id}'"
        }
        DemoScreen.Menu(
          category = category,
          selectedIndex = top.selectedIndex,
          breadcrumb = requireBreadcrumb(category.id),
        )
      }
      is NavFrame.Demo -> {
        val entry =
          catalog.findDemoById(top.demoId) ?: error("Unknown demo '${top.demoId}' in catalog")
        DemoScreen.Demo(entry = entry, breadcrumb = requireBreadcrumb(entry.id))
      }
    }

  private fun reduceBack(state: NavigationState): NavigationState =
    if (state.frames.size <= 1) {
      state
    } else {
      state.copy(frames = state.frames.dropLast(1))
    }

  private fun reduceMove(state: NavigationState, delta: Int): NavigationState {
    val top = state.current as? NavFrame.Menu ?: return state
    val category = requireCategory(top.categoryId)
    check(top.selectedIndex in category.children.indices) {
      "selectedIndex ${top.selectedIndex} out of bounds for '${category.id}'"
    }
    val last = category.children.lastIndex.toLong()
    val nextIndex = (top.selectedIndex.toLong() + delta.toLong()).coerceIn(0L, last).toInt()
    return replaceTopSelection(state, top, nextIndex)
  }

  private fun reduceSelectIndex(state: NavigationState, targetIndex: Int): NavigationState {
    val top = state.current as? NavFrame.Menu ?: return state
    val category = requireCategory(top.categoryId)
    val clamped = targetIndex.coerceIn(0, category.children.lastIndex)
    return replaceTopSelection(state, top, clamped)
  }

  private fun reduceSelectLast(state: NavigationState): NavigationState {
    val top = state.current as? NavFrame.Menu ?: return state
    val category = requireCategory(top.categoryId)
    return replaceTopSelection(state, top, category.children.lastIndex)
  }

  private fun replaceTopSelection(
    state: NavigationState,
    top: NavFrame.Menu,
    nextIndex: Int,
  ): NavigationState {
    if (nextIndex == top.selectedIndex) return state
    val updatedFrames = state.frames.dropLast(1) + top.copy(selectedIndex = nextIndex)
    return state.copy(frames = updatedFrames)
  }

  private fun reduceActivateSelected(state: NavigationState): NavigationState {
    val top = state.current as? NavFrame.Menu ?: return state
    val category = requireCategory(top.categoryId)
    check(top.selectedIndex in category.children.indices) {
      "selectedIndex ${top.selectedIndex} out of bounds for '${category.id}'"
    }
    val child = category.children[top.selectedIndex]
    return state.copy(frames = state.frames + frameFor(child))
  }

  private fun reduceOpen(state: NavigationState, nodeId: String): NavigationState {
    val top = state.current as? NavFrame.Menu ?: return state
    val category = requireCategory(top.categoryId)
    val childIndex = category.children.indexOfFirst { it.id == nodeId }
    if (childIndex < 0) return state
    val child = category.children[childIndex]
    val updatedParent =
      if (childIndex == top.selectedIndex) top else top.copy(selectedIndex = childIndex)
    return state.copy(frames = state.frames.dropLast(1) + updatedParent + frameFor(child))
  }

  private fun frameFor(node: DemoNode): NavFrame =
    when (node) {
      is DemoNode.Category -> NavFrame.Menu(categoryId = node.id, selectedIndex = 0)
      is DemoNode.DemoEntry -> NavFrame.Demo(demoId = node.id)
    }

  private fun requireCategory(categoryId: String): DemoNode.Category =
    catalog.findCategoryById(categoryId) ?: error("Unknown category '$categoryId' in catalog")

  private fun requireBreadcrumb(nodeId: String): List<DemoNode> =
    catalog.breadcrumbPathTo(nodeId) ?: error("Missing breadcrumb for '$nodeId' in catalog")
}
