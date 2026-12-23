package codes.ingram.rcli.conformance.corpus

import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.layout.Component
import androidx.compose.remote.core.operations.layout.managers.BoxLayout
import androidx.compose.remote.core.operations.layout.managers.CollapsiblePriority
import androidx.compose.remote.core.operations.layout.managers.ColumnLayout
import androidx.compose.remote.core.operations.layout.managers.FlowLayout
import androidx.compose.remote.core.operations.layout.managers.RowLayout
import androidx.compose.remote.creation.RemoteComposeContext
import androidx.compose.remote.creation.modifiers.RecordingModifier
import androidx.compose.remote.creation.modifiers.RectShape
import codes.ingram.rcli.conformance.corpus.FixtureCategory.LAYOUT
import codes.ingram.rcli.conformance.corpus.FixtureCategory.MODIFIER
import codes.ingram.rcli.conformance.corpus.LayoutSyntheticFixtures.CONTAINER_ID
import codes.ingram.rcli.conformance.corpus.LayoutSyntheticFixtures.FIRST_CHILD_ID
import codes.ingram.rcli.conformance.corpus.LayoutSyntheticFixtures.SECOND_CHILD_ID
import codes.ingram.rcli.conformance.corpus.LayoutSyntheticFixtures.THIRD_CHILD_ID
import codes.ingram.rcli.conformance.corpus.SyntheticFixtureSupport.COMPOSITIONAL_MEASURE_VERSION
import codes.ingram.rcli.conformance.corpus.SyntheticFixtureSupport.addPair
import codes.ingram.rcli.conformance.corpus.SyntheticFixtureSupport.buildDocument

/**
 * Programmatic layout and modifier `.rc` fixtures covering every RemoteCompose container and
 * modifier construct, each paired 1:1 with a symmetric negative control.
 */
object LayoutSyntheticFixtures {
  const val CONTAINER_ID: Int = 100
  const val FIRST_CHILD_ID: Int = 101
  const val SECOND_CHILD_ID: Int = 102
  const val THIRD_CHILD_ID: Int = 103

  /** Complete ordered catalog of layout and modifier fixtures with paired negative controls. */
  val all: List<SyntheticFixture> = buildList {
    addBasicContainers()
    addAdaptiveContainers()
    addCollapsibleContainers()
    addModifierGeometry()
    addVisibilityClipAndScroll()
    addRtlPair()
  }

  /** Looks up a fixture by [id], throwing [IllegalArgumentException] if absent. */
  fun byId(id: String): SyntheticFixture =
    requireNotNull(all.firstOrNull { it.id == id }) { "Unknown layout synthetic fixture: $id" }
}

private fun sized(id: Int, w: Int, h: Int) = RecordingModifier().componentId(id).size(w, h)

private fun RemoteComposeContext.leaf(id: Int, w: Int, h: Int) = box(sized(id, w, h))

private fun s(id: String, desc: String, build: () -> ByteArray) = FixtureSpec(id, desc, build)

private fun vp(w: Int, h: Int) = FixtureViewport(w, h)

private fun MutableList<SyntheticFixture>.addBasicContainers() {
  fun boxDoc(h: Int, v: Int) =
    buildDocument(200, 160, "box") {
      root { box(sized(CONTAINER_ID, 200, 160), h, v) { leaf(FIRST_CHILD_ID, 40, 30) } }
    }
  fun rowDoc(h: Int, v: Int) =
    buildDocument(240, 100, "row") {
      root {
        row(sized(CONTAINER_ID, 240, 100), h, v) {
          leaf(FIRST_CHILD_ID, 40, 20)
          leaf(SECOND_CHILD_ID, 40, 20)
        }
      }
    }
  fun colDoc(h: Int, v: Int) =
    buildDocument(160, 200, "col") {
      root {
        column(sized(CONTAINER_ID, 160, 200), h, v) {
          leaf(FIRST_CHILD_ID, 40, 20)
          leaf(SECOND_CHILD_ID, 40, 20)
        }
      }
    }
  addPair(
    LAYOUT,
    vp(200, 160),
    s("layout_box_centered", "Box centers child") { boxDoc(BoxLayout.CENTER, BoxLayout.CENTER) },
    s("layout_box_top_start", "Control: Box top-start") { boxDoc(BoxLayout.START, BoxLayout.TOP) },
  )
  addPair(
    LAYOUT,
    vp(240, 100),
    s("layout_row_spaced_centered", "Row SPACE_BETWEEN") {
      rowDoc(RowLayout.SPACE_BETWEEN, RowLayout.CENTER)
    },
    s("layout_row_tight_start", "Control: Row START") { rowDoc(RowLayout.START, RowLayout.TOP) },
  )
  addPair(
    LAYOUT,
    vp(160, 200),
    s("layout_column_spaced_centered", "Col SPACE_BETWEEN") {
      colDoc(ColumnLayout.CENTER, ColumnLayout.SPACE_BETWEEN)
    },
    s("layout_column_tight_top", "Control: Col START") {
      colDoc(ColumnLayout.START, ColumnLayout.TOP)
    },
  )
}

private fun MutableList<SyntheticFixture>.addAdaptiveContainers() {
  fun flowDoc(w: Int) =
    buildDocument(240, 160, "flow") {
      root {
        flow(sized(CONTAINER_ID, w, 160), FlowLayout.START, FlowLayout.TOP) {
          leaf(FIRST_CHILD_ID, 50, 24)
          leaf(SECOND_CHILD_ID, 50, 24)
          leaf(THIRD_CHILD_ID, 50, 24)
        }
      }
    }
  fun fitDoc(w: Int, h: Int) =
    buildDocument(240, 120, "fitBox") {
      root {
        fitBox(sized(CONTAINER_ID, w, h), BoxLayout.START, BoxLayout.TOP) {
          leaf(FIRST_CHILD_ID, 180, 60)
          leaf(SECOND_CHILD_ID, 80, 40)
        }
      }
    }
  fun stateDoc(active: Int) =
    buildDocument(200, 120, "state") {
      val stateId = addInteger(active)
      root {
        stateLayout(sized(CONTAINER_ID, 200, 120), stateId) {
          leaf(FIRST_CHILD_ID, 60, 30)
          leaf(SECOND_CHILD_ID, 140, 70)
        }
      }
    }
  addPair(
    LAYOUT,
    vp(240, 160),
    s("layout_flow_wraps_narrow", "Flow wraps at 120px") { flowDoc(120) },
    s("layout_flow_single_row_wide", "Control: single row") { flowDoc(240) },
  )
  addPair(
    LAYOUT,
    vp(240, 120),
    s("layout_fit_box_constrained_compact", "FitBox 80x40") { fitDoc(100, 80) },
    s("layout_fit_box_spacious_large", "Control: FitBox 180x60") { fitDoc(240, 120) },
  )
  addPair(
    LAYOUT,
    vp(200, 120),
    s("layout_state_branch_zero", "StateLayout state 0") { stateDoc(0) },
    s("layout_state_branch_one", "Control: state 1") { stateDoc(1) },
  )
}

private fun MutableList<SyntheticFixture>.addCollapsibleContainers() {
  fun rowDoc(w: Int) =
    buildDocument(200, 80, "cRow") {
      root {
        collapsibleRow(sized(CONTAINER_ID, w, 80), RowLayout.START, RowLayout.TOP) {
          box(sized(FIRST_CHILD_ID, 70, 30).collapsiblePriority(CollapsiblePriority.HORIZONTAL, 2f))
          box(
            sized(SECOND_CHILD_ID, 70, 30).collapsiblePriority(CollapsiblePriority.HORIZONTAL, 1f),
          )
        }
      }
    }
  fun colDoc(h: Int) =
    buildDocument(100, 160, "cCol") {
      root {
        collapsibleColumn(sized(CONTAINER_ID, 100, h), ColumnLayout.START, ColumnLayout.TOP) {
          box(sized(FIRST_CHILD_ID, 60, 50).collapsiblePriority(CollapsiblePriority.VERTICAL, 2f))
          box(sized(SECOND_CHILD_ID, 60, 50).collapsiblePriority(CollapsiblePriority.VERTICAL, 1f))
        }
      }
    }
  addPair(
    LAYOUT,
    vp(200, 80),
    s("layout_collapsible_row_constrained", "CollapsibleRow drops p1") { rowDoc(100) },
    s("layout_collapsible_row_spacious", "Control: keeps both") { rowDoc(200) },
  )
  addPair(
    LAYOUT,
    vp(100, 160),
    s("layout_collapsible_column_constrained", "CollapsibleColumn drops p1") { colDoc(80) },
    s("layout_collapsible_column_spacious", "Control: keeps both") { colDoc(160) },
  )
}

private fun MutableList<SyntheticFixture>.addModifierGeometry() {
  fun orderDoc(padFirst: Boolean) =
    buildDocument(300, 200, "order", COMPOSITIONAL_MEASURE_VERSION) {
      val base = RecordingModifier().componentId(CONTAINER_ID)
      val mod =
        if (padFirst) base.padding(30).width(200).height(100)
        else base.width(200).height(100).padding(30)
      root {
        box(mod, BoxLayout.START, BoxLayout.TOP) {
          box(RecordingModifier().componentId(FIRST_CHILD_ID).fillMaxSize())
        }
      }
    }
  fun weightDoc(w1: Float, w2: Float) =
    buildDocument(200, 80, "weight") {
      root {
        row(sized(CONTAINER_ID, 200, 80), RowLayout.START, RowLayout.TOP) {
          box(RecordingModifier().componentId(FIRST_CHILD_ID).horizontalWeight(w1).height(40))
          box(RecordingModifier().componentId(SECOND_CHILD_ID).horizontalWeight(w2).height(40))
        }
      }
    }
  addPair(
    MODIFIER,
    vp(300, 200),
    s("modifier_width_then_padding", "width(200).padding(30)") { orderDoc(false) },
    s("modifier_padding_then_width", "Control: padding(30).width(200)") { orderDoc(true) },
  )
  addPair(
    MODIFIER,
    vp(200, 80),
    s("modifier_horizontal_weight_asymmetric", "Row 1f vs 3f weights") { weightDoc(1f, 3f) },
    s("modifier_horizontal_weight_equal", "Control: 1f/1f weights") { weightDoc(1f, 1f) },
  )
}

private fun MutableList<SyntheticFixture>.addVisibilityClipAndScroll() {
  fun visDoc(state: Int) =
    buildDocument(200, 100, "vis") {
      val visId = Utils.idFromLong(addInteger(state)).toInt()
      root {
        row(sized(CONTAINER_ID, 200, 100), RowLayout.START, RowLayout.TOP) {
          box(sized(FIRST_CHILD_ID, 60, 40).visibility(visId))
          leaf(SECOND_CHILD_ID, 40, 40)
        }
      }
    }
  fun clipDoc(clipped: Boolean) =
    buildDocument(160, 120, "clip") {
      val mod =
        sized(CONTAINER_ID, 100, 80).let {
          if (clipped) it.clip(RectShape(0f, 0f, 100f, 80f)) else it
        }
      root { box(mod, BoxLayout.START, BoxLayout.TOP) { leaf(FIRST_CHILD_ID, 120, 90) } }
    }
  fun scrollDoc(scrollable: Boolean) =
    buildDocument(120, 80, "scroll") {
      val mod = sized(CONTAINER_ID, 120, 80).let { if (scrollable) it.verticalScroll() else it }
      root {
        column(mod, ColumnLayout.START, ColumnLayout.TOP) {
          leaf(FIRST_CHILD_ID, 100, 60)
          leaf(SECOND_CHILD_ID, 100, 60)
          leaf(THIRD_CHILD_ID, 100, 60)
        }
      }
    }
  val visVp = vp(200, 100)
  addPair(
    MODIFIER,
    visVp,
    s("modifier_visibility_gone", "GONE collapses space") { visDoc(Component.Visibility.GONE) },
    s("modifier_visibility_visible", "Control: VISIBLE") { visDoc(Component.Visibility.VISIBLE) },
  )
  addPair(
    MODIFIER,
    visVp,
    s("modifier_visibility_invisible", "INVISIBLE keeps space") {
      visDoc(Component.Visibility.INVISIBLE)
    },
    s("modifier_visibility_invisible_gone_control", "Control: GONE") {
      visDoc(Component.Visibility.GONE)
    },
  )
  addPair(
    MODIFIER,
    vp(160, 120),
    s("modifier_clip_rect", "Box applies RectShape clip") { clipDoc(true) },
    s("modifier_unclipped_control", "Control: unclipped") { clipDoc(false) },
  )
  addPair(
    MODIFIER,
    vp(120, 80),
    s("modifier_vertical_scroll", "Column verticalScroll") { scrollDoc(true) },
    s("modifier_unscrolled_control", "Control: unscrolled") { scrollDoc(false) },
  )
}

/**
 * RemoteCompose resolves RTL layout direction at wire-encoding time (matching upstream
 * `RemoteRowNode.render`), flipping `START` to `END` and reversing child emission order.
 */
private fun MutableList<SyntheticFixture>.addRtlPair() {
  fun dirDoc(rtl: Boolean) =
    buildDocument(200, 80, if (rtl) "rowRtl" else "rowLtr") {
      root {
        row(
          sized(CONTAINER_ID, 200, 80),
          if (rtl) RowLayout.END else RowLayout.START,
          RowLayout.TOP,
        ) {
          if (rtl) {
            leaf(SECOND_CHILD_ID, 60, 30)
            leaf(FIRST_CHILD_ID, 40, 30)
          } else {
            leaf(FIRST_CHILD_ID, 40, 30)
            leaf(SECOND_CHILD_ID, 60, 30)
          }
        }
      }
    }
  addPair(
    LAYOUT,
    vp(200, 80),
    s("layout_row_rtl", "RTL Row reverses child X") { dirDoc(true) },
    s("layout_row_ltr", "Control: LTR Row child X") { dirDoc(false) },
  )
}
