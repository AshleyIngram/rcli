package codes.ingram.rcli.demos.pack

import androidx.compose.remote.core.operations.layout.managers.BoxLayout
import androidx.compose.remote.core.operations.layout.managers.CollapsiblePriority
import androidx.compose.remote.core.operations.layout.managers.ColumnLayout
import androidx.compose.remote.core.operations.layout.managers.FlowLayout
import androidx.compose.remote.core.operations.layout.managers.RowLayout
import androidx.compose.remote.core.operations.layout.modifiers.ShapeType
import androidx.compose.remote.creation.RemoteComposeContext
import codes.ingram.rcli.demos.catalog.DemoNode.Category
import codes.ingram.rcli.demos.pack.DemoDocumentBuilder.build

/** Demo Pack 1 — Layouts & Modifiers category (with nested Adaptive & Modifiers sub-category). */
internal object LayoutsDemos {
  const val DASHBOARD_LEFT_ID = 1101
  const val DASHBOARD_RIGHT_ID = 1102
  const val FLOW_BADGE_BASE_ID = 1200
  const val COLLAPSIBLE_P3_ID = 1301
  const val COLLAPSIBLE_P2_ID = 1302
  const val COLLAPSIBLE_P1_ID = 1303

  private val LABELS = listOf("Layouts", "Unicode", "Themes", "Borders", "Scroll", "Weights")
  private val COLORS = listOf(CYAN, EMERALD, AMBER, ROSE, VIOLET, CYAN)

  fun category(): Category {
    val cId = "layouts-responsive-collapsible"
    val sId = "layouts-borders-and-scroll"
    val c1 = entry(cId, "CollapsibleRow", "Drops pills.", "layout,collapsible", ::collapsible)
    val c2 = entry(sId, "Borders & Scroll", "Borders + scroll.", "modifier,scroll", ::bordersScroll)
    val sub =
      Category("layouts-adaptive", "Adaptive & Modifiers", "Adaptive demos.", listOf(c1, c2))
    val d1 =
      entry("layouts-nested-dashboard", "Dashboard", "1:2 weights.", "layout,weights", ::dash)
    val d2 = entry("layouts-flow-badges", "Flow Badges", "Flow wrap.", "layout,flow", ::flowBadges)
    return Category(
      "layouts",
      "Layouts & Modifiers",
      "Weights, flow & scroll.",
      listOf(d1, d2, sub),
    )
  }

  private fun dash() =
    build("Nested Dashboard") {
      page("Nested Dashboard", "Row / Column / Box + 1:2 weights") {
        gap()
        row(mod().fillMaxWidth().verticalWeight(1f)) {
          val left = mod(DASHBOARD_LEFT_ID).horizontalWeight(1f).fillMaxHeight().card(CYAN)
          column(left.spacedBy(16f)) {
            demoText("Sidebar", CYAN, bold = true)
            demoText("Online", EMERALD)
            demoText("Nodes: 4", FG_MUTED)
          }
          column(mod(DASHBOARD_RIGHT_ID).horizontalWeight(2f).fillMaxHeight()) {
            cBox(mod().fillMaxWidth().verticalWeight(1f).card(EMERALD)) {
              demoText("KPI: 99.9% Uptime", FG_PRIMARY, bold = true)
            }
            gap()
            val det = mod().fillMaxWidth().height(112).card(AMBER, r = 0f)
            box(det, BoxLayout.START, BoxLayout.CENTER) { demoText("Region: us-west", FG_MUTED) }
          }
        }
      }
    }

  private fun flowBadges() =
    build("Flow Wrapping Badges") {
      page("Flow Layout", "Badges wrap automatically across lines") {
        gap()
        flow(mod().fillMaxWidth().spacedBy(8f), FlowLayout.START, FlowLayout.TOP) {
          LABELS.forEachIndexed { i, label ->
            cBox(mod(FLOW_BADGE_BASE_ID + i).width(96).height(48).card(COLORS[i])) {
              demoText(label, FG_PRIMARY, bold = true)
            }
          }
        }
      }
    }

  private fun collapsible() =
    build("Responsive CollapsibleRow") {
      page("CollapsibleRow", "Drops lower-priority pills when narrow") {
        gap()
        val rowM = mod().fillMaxWidth().height(48).spacedBy(8f)
        collapsibleRow(rowM, RowLayout.START, RowLayout.CENTER) {
          pill(COLLAPSIBLE_P3_ID, "CORE [P3]", EMERALD, 3f)
          pill(COLLAPSIBLE_P2_ID, "STATS [P2]", CYAN, 2f)
          pill(COLLAPSIBLE_P1_ID, "EXTRA [P1]", AMBER, 1f)
        }
        gap()
        demoText("Priority order: P3 > P2 > P1 (shrink to collapse)", FG_MUTED)
      }
    }

  private fun bordersScroll() =
    build("Borders & Scroll") {
      page("Borders & Scroll", "Rounded/Sharp/Heavy + scroll panes") {
        gap()
        row(mod().fillMaxWidth().height(48)) {
          chip("ROUNDED", 1f, 8f, CYAN)
          chip("SHARP", 1f, 0f, AMBER)
          chip("HEAVY", 3f, 0f, ROSE)
        }
        gap()
        scrollPanes()
        gap()
        demoText("Wheel pans vertical list • drag pans horizontal strip", FG_MUTED)
      }
    }
}

private fun RemoteComposeContext.pill(id: Int, s: String, c: Int, p: Float) {
  val m =
    mod(id).width(160).height(48).card(c).collapsiblePriority(CollapsiblePriority.HORIZONTAL, p)
  cBox(m) { demoText(s, c, bold = true) }
}

private fun RemoteComposeContext.chip(s: String, w: Float, r: Float, c: Int) =
  cBox(mod().horizontalWeight(1f).fillMaxHeight().card(c, r = r, w = w)) {
    demoText(s, c, bold = true)
  }

private fun RemoteComposeContext.scrollPanes() {
  row(mod().fillMaxWidth().height(160)) {
    box(mod().horizontalWeight(1f).fillMaxHeight().card(CYAN)) {
      column(mod().fillMaxSize().verticalScroll(), ColumnLayout.START, ColumnLayout.TOP) {
        for (i in 1..14) demoText("Item ${i.toString().padStart(2, '0')} - Scroll row", FG_PRIMARY)
      }
    }
    box(mod().horizontalWeight(1f).fillMaxHeight().card(VIOLET)) {
      row(mod().fillMaxSize().horizontalScroll().spacedBy(8f), RowLayout.START, RowLayout.CENTER) {
        for (c in 'A'..'F') {
          val m = mod().width(80).height(48).background(BG_CANVAS)
          cBox(m.border(1f, 8f, VIOLET, ShapeType.ROUNDED_RECTANGLE)) {
            demoText("Col $c", FG_PRIMARY, bold = true)
          }
        }
      }
    }
  }
}
