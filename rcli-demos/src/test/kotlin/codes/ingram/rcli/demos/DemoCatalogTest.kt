package codes.ingram.rcli.demos

import codes.ingram.rcli.ansi.emit.StandardFrameEmitter
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import codes.ingram.rcli.core.surface.CellGridSnapshot
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.demos.catalog.DemoCatalog
import codes.ingram.rcli.demos.catalog.DemoNode
import codes.ingram.rcli.kitty.KittyTerminalProfile
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class DemoCatalogTest {
  @Test
  fun defaultCatalog_nestedTreeAndLookups_resolvesAllNodesBreadcrumbsAndNegativeControls() {
    val catalog = DemoCatalog.default
    assertThat(catalog.root.id).isEqualTo(DemoCatalog.ROOT_ID)
    assertThat(catalog.root.children.map { it.id })
      .containsExactly(
        "layouts",
        "text",
        "themes",
        "canvas",
        "bitmaps",
        "animations",
        "interactivity",
        "showcase",
      )
      .inOrder()

    val allDemos = catalog.allDemos()
    val allCategories = catalog.allCategories()
    assertThat(allDemos.map { it.id }).hasSize(27)
    assertThat(catalog.root.totalDemoCount).isEqualTo(allDemos.size)
    assertThat(allCategories.map { it.id })
      .containsExactly(
        "root",
        "layouts",
        "layouts-adaptive",
        "text",
        "themes",
        "canvas",
        "bitmaps",
        "animations",
        "interactivity",
        "showcase",
      )
      .inOrder()

    for (demo in allDemos) {
      assertThat(catalog.findDemoById(demo.id)).isSameInstanceAs(demo)
      assertThat(catalog.findNodeById(demo.id)).isSameInstanceAs(demo)
      assertThat(catalog.findCategoryById(demo.id)).isNull()
    }
    for (category in allCategories) {
      assertThat(catalog.findCategoryById(category.id)).isSameInstanceAs(category)
      assertThat(catalog.findNodeById(category.id)).isSameInstanceAs(category)
      assertThat(catalog.findDemoById(category.id)).isNull()
    }

    val deepPath = catalog.breadcrumbPathTo("layouts-responsive-collapsible")
    assertThat(deepPath?.map { it.id })
      .containsExactly("root", "layouts", "layouts-adaptive", "layouts-responsive-collapsible")
      .inOrder()
    val canvasPath = catalog.breadcrumbPathTo("canvas-transforms-and-clip")
    assertThat(canvasPath?.map { it.id })
      .containsExactly("root", "canvas", "canvas-transforms-and-clip")
      .inOrder()
    val bitmapsPath = catalog.breadcrumbPathTo("bitmaps-tint-and-overlays")
    assertThat(bitmapsPath?.map { it.id })
      .containsExactly("root", "bitmaps", "bitmaps-tint-and-overlays")
      .inOrder()
    val animationsPath = catalog.breadcrumbPathTo("animations-touch-scrub")
    assertThat(animationsPath?.map { it.id })
      .containsExactly("root", "animations", "animations-touch-scrub")
      .inOrder()
    val interactivityPath = catalog.breadcrumbPathTo("interactivity-focus-grid")
    assertThat(interactivityPath?.map { it.id })
      .containsExactly("root", "interactivity", "interactivity-focus-grid")
      .inOrder()
    val showcasePath = catalog.breadcrumbPathTo("showcase-media-player")
    assertThat(showcasePath?.map { it.id })
      .containsExactly("root", "showcase", "showcase-media-player")
      .inOrder()

    // Negative controls
    assertThat(catalog.findNodeById("")).isNull()
    assertThat(catalog.findNodeById("   ")).isNull()
    assertThat(catalog.findNodeById("nonexistent-demo")).isNull()
    assertThat(catalog.findDemoById("layouts")).isNull()
    assertThat(catalog.findDemoById("canvas")).isNull()
    assertThat(catalog.findDemoById("bitmaps")).isNull()
    assertThat(catalog.findDemoById("animations")).isNull()
    assertThat(catalog.findDemoById("interactivity")).isNull()
    assertThat(catalog.findDemoById("showcase")).isNull()
    assertThat(catalog.breadcrumbPathTo("nonexistent-demo")).isNull()
  }

  @Test
  fun demoNode_invalidIdsTagsOrDuplicateSubtree_throwsIllegalArgument() {
    val sampleEntry =
      DemoNode.DemoEntry("valid-demo", "Valid", "Valid desc", listOf("tag")) { byteArrayOf(1) }

    assertFailsWith<IllegalArgumentException> {
      DemoNode.DemoEntry("", "Title", "Desc") { byteArrayOf(1) }
    }
    assertFailsWith<IllegalArgumentException> {
      DemoNode.DemoEntry("Bad_Slug", "Title", "Desc") { byteArrayOf(1) }
    }
    assertFailsWith<IllegalArgumentException> {
      DemoNode.DemoEntry("slash/id", "Title", "Desc") { byteArrayOf(1) }
    }
    assertFailsWith<IllegalArgumentException> {
      DemoNode.DemoEntry("valid-id", "   ", "Desc") { byteArrayOf(1) }
    }
    assertFailsWith<IllegalArgumentException> {
      DemoNode.DemoEntry("valid-id", "Title", "   ") { byteArrayOf(1) }
    }
    assertFailsWith<IllegalArgumentException> {
      DemoNode.DemoEntry("valid-id", "Title", "Desc", listOf("ok", " ")) { byteArrayOf(1) }
    }
    assertFailsWith<IllegalArgumentException> {
      DemoNode.DemoEntry("valid-id", "Title", "Desc", listOf("dup", "dup")) { byteArrayOf(1) }
    }
    assertFailsWith<IllegalArgumentException> {
      DemoNode.Category("empty-cat", "Empty", "Desc", emptyList())
    }
    assertFailsWith<IllegalArgumentException> {
      val dup = DemoNode.DemoEntry("valid-demo", "Dup", "Desc") { byteArrayOf(2) }
      val nested = DemoNode.Category("sub-cat", "Sub", "Desc", listOf(dup))
      DemoNode.Category("root-cat", "Root", "Desc", listOf(sampleEntry, nested))
    }
    assertFailsWith<IllegalArgumentException> {
      val sameAsParent = DemoNode.DemoEntry("parent-id", "Dup", "Desc") { byteArrayOf(2) }
      DemoNode.Category("parent-id", "Parent", "Desc", listOf(sameAsParent))
    }
  }

  @Test
  fun demoNode_mutatedCallerCollectionsAndBytes_preservesDefensiveCopies() {
    val backing = byteArrayOf(10, 20, 30)
    val mutableTags = mutableListOf("alpha")
    val entry = DemoNode.DemoEntry("defensive-demo", "Def", "Desc", mutableTags) { backing }
    mutableTags.add("mutated")
    assertThat(entry.tags).containsExactly("alpha")

    val firstBuild = entry.buildDocument()
    firstBuild[0] = 99
    assertThat(entry.buildDocument()).isEqualTo(byteArrayOf(10, 20, 30))

    val mutableChildren = mutableListOf<DemoNode>(entry)
    val category = DemoNode.Category("defensive-cat", "Cat", "Desc", mutableChildren)
    mutableChildren.clear()
    assertThat(category.children).hasSize(1)
  }

  @Test
  fun buildDocument_allCatalogDemos_rendersDeterministicallyWithZeroUnsupportedOpcodes() {
    val emitter = StandardFrameEmitter()
    val viewports =
      listOf(
        TerminalMetrics(columns = 1, rows = 1),
        TerminalMetrics(columns = 36, rows = 12),
        TerminalMetrics(columns = 40, rows = 14),
        TerminalMetrics(columns = 80, rows = 24),
      )
    for (demo in DemoCatalog.default.allDemos()) {
      val firstBytes = demo.buildDocument()
      val secondBytes = demo.buildDocument()
      assertThat(firstBytes).isNotEmpty()
      assertThat(firstBytes).isEqualTo(secondBytes)

      val renderedA = renderDemo(firstBytes)
      val renderedB = renderDemo(secondBytes)
      if ("agsl" in demo.tags) {
        val kittyPlayer =
          TerminalDocumentPlayer(profile = KittyTerminalProfile(), clock = DemoTestClock())
        kittyPlayer.setViewport(TerminalMetrics(columns = 80, rows = 24))
        assertThat(kittyPlayer.load(firstBytes).unsupportedOpcodeCount).isEqualTo(0)
      } else {
        assertThat(renderedA.report.unsupportedOpcodeCount).isEqualTo(0)
      }
      assertThat(renderedA.report.totalOperations).isGreaterThan(0)
      assertThat(renderedA.frame.grid).isEqualTo(renderedB.frame.grid)

      val hasVisibleInk =
        renderedA.frame.grid.allCells().any { (_, _, cell) -> cell.grapheme.isNotBlank() }
      assertThat(hasVisibleInk).isTrue()
      assertThat(emitter.emitFull(renderedA.frame)).isNotEmpty()

      for (vp in viewports) {
        assertValidContinuations(renderDemo(firstBytes, metrics = vp).frame.grid)
      }
    }
  }

  private fun assertValidContinuations(grid: CellGridSnapshot) {
    for (row in 0 until grid.rows) {
      for (col in 0 until grid.columns) {
        if (grid[col, row].isContinuation) {
          assertThat(col).isGreaterThan(0)
          assertThat(grid[col - 1, row].displayWidth).isEqualTo(2)
        }
      }
    }
  }
}
