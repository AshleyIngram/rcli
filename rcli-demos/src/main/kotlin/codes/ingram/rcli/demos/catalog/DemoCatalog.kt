package codes.ingram.rcli.demos.catalog

import codes.ingram.rcli.demos.pack.AnimationsDemos
import codes.ingram.rcli.demos.pack.BitmapsDemos
import codes.ingram.rcli.demos.pack.CanvasDemos
import codes.ingram.rcli.demos.pack.InteractivityDemos
import codes.ingram.rcli.demos.pack.LayoutsDemos
import codes.ingram.rcli.demos.pack.ShowcaseDemos
import codes.ingram.rcli.demos.pack.TextDemos
import codes.ingram.rcli.demos.pack.ThemesDemos

/** Indexed registry over a [DemoNode.Category] root with O(1) lookup, DFS order & breadcrumbs. */
class DemoCatalog(val root: DemoNode.Category) {
  private val nodesById = LinkedHashMap<String, DemoNode>()
  private val parentsById = HashMap<String, DemoNode.Category>()
  private val demosInOrder: List<DemoNode.DemoEntry>
  private val categoriesInOrder: List<DemoNode.Category>

  init {
    val demos = ArrayList<DemoNode.DemoEntry>()
    val cats = ArrayList<DemoNode.Category>()
    fun walk(node: DemoNode, parent: DemoNode.Category?) {
      nodesById[node.id] = node
      if (parent != null) parentsById[node.id] = parent
      when (node) {
        is DemoNode.DemoEntry -> demos.add(node)
        is DemoNode.Category -> {
          cats.add(node)
          node.children.forEach { walk(it, node) }
        }
      }
    }
    walk(root, null)
    demosInOrder = demos.toList()
    categoriesInOrder = cats.toList()
  }

  fun findNodeById(id: String): DemoNode? = nodesById[id]

  fun findDemoById(id: String): DemoNode.DemoEntry? = nodesById[id] as? DemoNode.DemoEntry

  fun findCategoryById(id: String): DemoNode.Category? = nodesById[id] as? DemoNode.Category

  fun allDemos(): List<DemoNode.DemoEntry> = demosInOrder

  fun allCategories(): List<DemoNode.Category> = categoriesInOrder

  /** Returns the inclusive path `[root, ..., target]` for [id], or `null` if absent. */
  fun breadcrumbPathTo(id: String): List<DemoNode>? {
    var cur: DemoNode? = nodesById[id] ?: return null
    return buildList {
      while (cur != null) {
        add(cur)
        cur = parentsById[cur.id]
      }
    }
      .asReversed()
  }

  companion object {
    const val ROOT_ID: String = "root"

    val default: DemoCatalog by lazy {
      val kids =
        listOf(
          LayoutsDemos.category(),
          TextDemos.category(),
          ThemesDemos.category(),
          CanvasDemos.category(),
          BitmapsDemos.category(),
          AnimationsDemos.category(),
          InteractivityDemos.category(),
          ShowcaseDemos.category(),
        )
      DemoCatalog(DemoNode.Category(ROOT_ID, "rcli Demos", "RemoteCompose terminal demos.", kids))
    }
  }
}
