package codes.ingram.rcli.conformance.corpus

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.RemoteComposeBuffer
import androidx.compose.remote.core.operations.Theme
import androidx.compose.remote.core.operations.layout.Component
import androidx.compose.remote.core.operations.layout.LayoutComponent
import androidx.compose.remote.core.operations.layout.managers.StateLayout
import androidx.compose.remote.core.operations.layout.modifiers.ClipRectModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.ScrollModifierOperation
import codes.ingram.rcli.conformance.corpus.LayoutSyntheticFixtures.CONTAINER_ID
import codes.ingram.rcli.conformance.corpus.LayoutSyntheticFixtures.FIRST_CHILD_ID
import codes.ingram.rcli.conformance.corpus.LayoutSyntheticFixtures.SECOND_CHILD_ID
import codes.ingram.rcli.conformance.corpus.LayoutSyntheticFixtures.THIRD_CHILD_ID
import codes.ingram.rcli.conformance.tier1.FakeRemoteClock
import codes.ingram.rcli.conformance.tier1.ReferenceHeadlessRemoteContext
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class LayoutSyntheticFixturesTest {
  @Test
  fun syntheticFixture_invalidArguments_throwsIllegalArgument() {
    val validBytes = { byteArrayOf(1) }
    assertFailsWith<IllegalArgumentException> {
      SyntheticFixture(
        " ",
        FixtureCategory.LAYOUT,
        FixturePolarity.POSITIVE,
        null,
        "d",
        bytesBuilder = validBytes,
      )
    }
    assertFailsWith<IllegalArgumentException> {
      SyntheticFixture(
        "a",
        FixtureCategory.LAYOUT,
        FixturePolarity.POSITIVE,
        null,
        " ",
        bytesBuilder = validBytes,
      )
    }
    assertFailsWith<IllegalArgumentException> {
      SyntheticFixture(
        "a",
        FixtureCategory.LAYOUT,
        FixturePolarity.POSITIVE,
        " ",
        "d",
        bytesBuilder = validBytes,
      )
    }
    assertFailsWith<IllegalArgumentException> {
      SyntheticFixture(
        "a",
        FixtureCategory.LAYOUT,
        FixturePolarity.POSITIVE,
        "a",
        "d",
        bytesBuilder = validBytes,
      )
    }
    assertFailsWith<IllegalArgumentException> { FixtureViewport(width = 0, height = 100) }
    assertFailsWith<IllegalArgumentException> { FixtureViewport(width = 100, height = -1) }
  }

  @Test
  fun buildBytes_repeatedCallsAndMutation_returnsDeterministicIndependentCopy() {
    val fixture = LayoutSyntheticFixtures.byId("layout_box_centered")
    val first = fixture.buildBytes()
    val second = fixture.buildBytes()
    assertThat(first).isNotEmpty()
    assertThat(first).isEqualTo(second)

    // Negative control: mutating caller's returned array must not corrupt future buildBytes calls.
    first[0] = (first[0].toInt() xor 0xFF).toByte()
    val third = fixture.buildBytes()
    assertThat(third).isEqualTo(second)
    assertThat(third).isNotEqualTo(first)
  }

  @Test
  fun all_catalogInvariants_enforcesUniqueIdsAndSymmetricPairs() {
    val fixtures = LayoutSyntheticFixtures.all
    assertThat(fixtures).isNotEmpty()
    val byId = fixtures.associateBy { it.id }
    assertThat(byId).hasSize(fixtures.size)

    val positives = fixtures.filter { it.polarity == FixturePolarity.POSITIVE }
    val negatives = fixtures.filter { it.polarity == FixturePolarity.NEGATIVE_CONTROL }
    assertThat(positives).hasSize(negatives.size)

    for (fixture in fixtures) {
      val controlId = requireNotNull(fixture.pairedControlId) { "${fixture.id} missing pair" }
      val partner = requireNotNull(byId[controlId]) { "${fixture.id} partner $controlId missing" }
      assertThat(partner.pairedControlId).isEqualTo(fixture.id)
      assertThat(partner.polarity).isNotEqualTo(fixture.polarity)
      assertThat(partner.category).isEqualTo(fixture.category)
    }

    assertFailsWith<IllegalArgumentException> {
      LayoutSyntheticFixtures.byId("nonexistent_fixture")
    }
  }

  @Test
  fun all_inflateMeasureAndPaint_succeedsWithRootLayoutComponent() {
    for (fixture in LayoutSyntheticFixtures.all) {
      val bytes1 = fixture.buildBytes()
      val bytes2 = fixture.buildBytes()
      assertThat(bytes1).isEqualTo(bytes2)

      val rendered = renderFixture(fixture)
      assertThat(rendered.document.rootLayoutComponent).isNotNull()
      assertThat(rendered.component(CONTAINER_ID)).isNotNull()
    }
  }

  @Test
  fun boxFixtures_centeredVsTopStart_divergesChildCoordinates() {
    val centered = renderFixture(LayoutSyntheticFixtures.byId("layout_box_centered"))
    val topStart = renderFixture(LayoutSyntheticFixtures.byId("layout_box_top_start"))

    val centeredChild = centered.component(FIRST_CHILD_ID)
    val topStartChild = topStart.component(FIRST_CHILD_ID)

    assertThat(centeredChild.x).isEqualTo(80f)
    assertThat(centeredChild.y).isEqualTo(65f)
    assertThat(topStartChild.x).isEqualTo(0f)
    assertThat(topStartChild.y).isEqualTo(0f)
  }

  @Test
  fun rowFixtures_spacedCenteredVsTightStart_divergesChildPlacement() {
    val spaced = renderFixture(LayoutSyntheticFixtures.byId("layout_row_spaced_centered"))
    val tight = renderFixture(LayoutSyntheticFixtures.byId("layout_row_tight_start"))

    val spacedSecond = spaced.component(SECOND_CHILD_ID)
    val tightSecond = tight.component(SECOND_CHILD_ID)

    assertThat(spacedSecond.x).isEqualTo(200f)
    assertThat(spacedSecond.y).isEqualTo(40f)
    assertThat(tightSecond.x).isEqualTo(40f)
    assertThat(tightSecond.y).isEqualTo(0f)
  }

  @Test
  fun columnFixtures_spacedCenteredVsTightTop_divergesChildPlacement() {
    val spaced = renderFixture(LayoutSyntheticFixtures.byId("layout_column_spaced_centered"))
    val tight = renderFixture(LayoutSyntheticFixtures.byId("layout_column_tight_top"))

    val spacedSecond = spaced.component(SECOND_CHILD_ID)
    val tightSecond = tight.component(SECOND_CHILD_ID)

    assertThat(spacedSecond.x).isEqualTo(60f)
    assertThat(spacedSecond.y).isEqualTo(180f)
    assertThat(tightSecond.x).isEqualTo(0f)
    assertThat(tightSecond.y).isEqualTo(20f)
  }

  @Test
  fun flowFixtures_narrowVsWide_wrapsThirdChildOntoSecondRow() {
    val narrow = renderFixture(LayoutSyntheticFixtures.byId("layout_flow_wraps_narrow"))
    val wide = renderFixture(LayoutSyntheticFixtures.byId("layout_flow_single_row_wide"))

    val narrowFirst = narrow.component(FIRST_CHILD_ID)
    val narrowThird = narrow.component(THIRD_CHILD_ID)
    val wideFirst = wide.component(FIRST_CHILD_ID)
    val wideThird = wide.component(THIRD_CHILD_ID)

    assertThat(narrowThird.y).isGreaterThan(narrowFirst.y)
    assertThat(narrowThird.x).isEqualTo(narrowFirst.x)
    assertThat(wideThird.y).isEqualTo(wideFirst.y)
    assertThat(wideThird.x).isEqualTo(100f)
  }

  @Test
  fun fitBoxFixtures_constrainedVsSpacious_selectsDistinctBranch() {
    val constrained =
      renderFixture(LayoutSyntheticFixtures.byId("layout_fit_box_constrained_compact"))
    val spacious = renderFixture(LayoutSyntheticFixtures.byId("layout_fit_box_spacious_large"))

    assertThat(constrained.component(FIRST_CHILD_ID).isGone).isTrue()
    assertThat(constrained.component(SECOND_CHILD_ID).isVisible).isTrue()

    assertThat(spacious.component(FIRST_CHILD_ID).isVisible).isTrue()
    assertThat(spacious.component(SECOND_CHILD_ID).isGone).isTrue()
  }

  @Test
  fun stateLayoutFixtures_stateZeroVsStateOne_switchesActiveBranch() {
    val stateZero = renderFixture(LayoutSyntheticFixtures.byId("layout_state_branch_zero"))
    val stateOne = renderFixture(LayoutSyntheticFixtures.byId("layout_state_branch_one"))

    val layoutZero = stateZero.component(CONTAINER_ID) as StateLayout
    val layoutOne = stateOne.component(CONTAINER_ID) as StateLayout

    assertThat(layoutZero.currentLayoutIndex).isEqualTo(0)
    assertThat(layoutZero.getLayout(layoutZero.currentLayoutIndex).componentId)
      .isEqualTo(FIRST_CHILD_ID)
    assertThat(stateZero.component(FIRST_CHILD_ID).width).isEqualTo(60f)
    assertThat(stateZero.component(FIRST_CHILD_ID).height).isEqualTo(30f)
    assertThat(stateZero.component(SECOND_CHILD_ID).isVisible).isFalse()

    assertThat(layoutOne.currentLayoutIndex).isEqualTo(1)
    assertThat(layoutOne.getLayout(layoutOne.currentLayoutIndex).componentId)
      .isEqualTo(SECOND_CHILD_ID)
    assertThat(stateOne.component(SECOND_CHILD_ID).isVisible).isTrue()
    assertThat(stateOne.component(SECOND_CHILD_ID).width).isEqualTo(140f)
    assertThat(stateOne.component(SECOND_CHILD_ID).height).isEqualTo(70f)
  }

  @Test
  fun collapsibleRowFixtures_constrainedVsSpacious_collapsesLowerPriorityChild() {
    val constrained =
      renderFixture(LayoutSyntheticFixtures.byId("layout_collapsible_row_constrained"))
    val spacious = renderFixture(LayoutSyntheticFixtures.byId("layout_collapsible_row_spacious"))

    assertThat(constrained.component(FIRST_CHILD_ID).isVisible).isTrue()
    assertThat(constrained.component(SECOND_CHILD_ID).isGone).isTrue()

    assertThat(spacious.component(FIRST_CHILD_ID).isVisible).isTrue()
    assertThat(spacious.component(SECOND_CHILD_ID).isVisible).isTrue()
  }

  @Test
  fun collapsibleColumnFixtures_constrainedVsSpacious_collapsesLowerPriorityChild() {
    val constrained =
      renderFixture(LayoutSyntheticFixtures.byId("layout_collapsible_column_constrained"))
    val spacious = renderFixture(LayoutSyntheticFixtures.byId("layout_collapsible_column_spacious"))

    assertThat(constrained.component(FIRST_CHILD_ID).isVisible).isTrue()
    assertThat(constrained.component(SECOND_CHILD_ID).isGone).isTrue()

    assertThat(spacious.component(FIRST_CHILD_ID).isVisible).isTrue()
    assertThat(spacious.component(SECOND_CHILD_ID).isVisible).isTrue()
  }

  @Test
  fun modifierOrderingFixtures_widthThenPaddingVsPaddingThenWidth_divergesMeasuredBounds() {
    val widthFirst = renderFixture(LayoutSyntheticFixtures.byId("modifier_width_then_padding"))
    val paddingFirst = renderFixture(LayoutSyntheticFixtures.byId("modifier_padding_then_width"))

    val widthFirstOuter = widthFirst.component(CONTAINER_ID)
    val widthFirstInner = widthFirst.component(FIRST_CHILD_ID)
    val paddingFirstOuter = paddingFirst.component(CONTAINER_ID)
    val paddingFirstInner = paddingFirst.component(FIRST_CHILD_ID)

    assertThat(widthFirstOuter.width).isEqualTo(200f)
    assertThat(widthFirstOuter.height).isEqualTo(100f)
    assertThat(widthFirstInner.width).isEqualTo(140f)
    assertThat(widthFirstInner.height).isEqualTo(40f)

    assertThat(paddingFirstOuter.width).isEqualTo(260f)
    assertThat(paddingFirstOuter.height).isEqualTo(160f)
    assertThat(paddingFirstInner.width).isEqualTo(200f)
    assertThat(paddingFirstInner.height).isEqualTo(100f)
  }

  @Test
  fun weightFixtures_asymmetricVsEqual_distributesHorizontalWidthsProportionally() {
    val asymmetric =
      renderFixture(LayoutSyntheticFixtures.byId("modifier_horizontal_weight_asymmetric"))
    val equal = renderFixture(LayoutSyntheticFixtures.byId("modifier_horizontal_weight_equal"))

    assertThat(asymmetric.component(FIRST_CHILD_ID).width).isEqualTo(50f)
    assertThat(asymmetric.component(SECOND_CHILD_ID).width).isEqualTo(150f)

    assertThat(equal.component(FIRST_CHILD_ID).width).isEqualTo(100f)
    assertThat(equal.component(SECOND_CHILD_ID).width).isEqualTo(100f)
  }

  @Test
  fun visibilityFixtures_goneInvisibleAndVisible_divergesVisibilityAndSiblingPosition() {
    val gone = renderFixture(LayoutSyntheticFixtures.byId("modifier_visibility_gone"))
    val visible = renderFixture(LayoutSyntheticFixtures.byId("modifier_visibility_visible"))
    val invisible = renderFixture(LayoutSyntheticFixtures.byId("modifier_visibility_invisible"))
    val invisibleControl =
      renderFixture(LayoutSyntheticFixtures.byId("modifier_visibility_invisible_gone_control"))

    assertThat(gone.component(FIRST_CHILD_ID).isGone).isTrue()
    assertThat(gone.component(SECOND_CHILD_ID).x).isEqualTo(0f)

    assertThat(visible.component(FIRST_CHILD_ID).isVisible).isTrue()
    assertThat(visible.component(SECOND_CHILD_ID).x).isEqualTo(60f)

    assertThat(invisible.component(FIRST_CHILD_ID).isInvisible).isTrue()
    assertThat(invisible.component(FIRST_CHILD_ID).isVisible).isFalse()
    assertThat(invisible.component(SECOND_CHILD_ID).x).isEqualTo(60f)

    assertThat(invisibleControl.component(FIRST_CHILD_ID).isGone).isTrue()
    assertThat(invisibleControl.component(SECOND_CHILD_ID).x).isEqualTo(0f)
  }

  @Test
  fun clipFixtures_clippedVsUnclipped_divergesClipModifierAndPaintCalls() {
    val clipped = renderFixture(LayoutSyntheticFixtures.byId("modifier_clip_rect"))
    val unclipped = renderFixture(LayoutSyntheticFixtures.byId("modifier_unclipped_control"))

    val clippedOps =
      (clipped.component(CONTAINER_ID) as LayoutComponent)
        .componentModifiers
        .list
        .filterIsInstance<ClipRectModifierOperation>()
    val unclippedOps =
      (unclipped.component(CONTAINER_ID) as LayoutComponent)
        .componentModifiers
        .list
        .filterIsInstance<ClipRectModifierOperation>()

    assertThat(clippedOps).hasSize(1)
    assertThat(clipped.paintContext.clipRects).contains(RecordedClipRect(0f, 0f, 100f, 80f))
    assertThat(unclippedOps).isEmpty()
    assertThat(unclipped.paintContext.clipRects).isEmpty()
  }

  @Test
  fun scrollFixtures_verticalScrollVsUnscrolled_divergesScrollModifierAndDimensions() {
    val scrollable = renderFixture(LayoutSyntheticFixtures.byId("modifier_vertical_scroll"))
    val unscrolled = renderFixture(LayoutSyntheticFixtures.byId("modifier_unscrolled_control"))

    val scrollOp =
      (scrollable.component(CONTAINER_ID) as LayoutComponent)
        .componentModifiers
        .list
        .filterIsInstance<ScrollModifierOperation>()
        .single()
    val unscrolledOps =
      (unscrolled.component(CONTAINER_ID) as LayoutComponent)
        .componentModifiers
        .list
        .filterIsInstance<ScrollModifierOperation>()

    assertThat(scrollOp.isVerticalScroll).isTrue()
    assertThat(scrollOp.handlesVerticalScroll()).isTrue()
    assertThat(scrollOp.contentDimension).isEqualTo(180f)
    assertThat(scrollOp.scrollAxisRange?.maxValue).isEqualTo(100f)
    assertThat(scrollOp.scrollByOffset(scrollable.context, -40)).isNotEqualTo(0)
    assertThat(scrollOp.scrollY).isEqualTo(-40f)

    assertThat(unscrolledOps).isEmpty()
    assertThat(unscrolled.component(CONTAINER_ID).scrollY).isEqualTo(0f)
  }

  @Test
  fun rtlFixtures_rtlVsLtr_reversesHorizontalChildOrder() {
    val rtl = renderFixture(LayoutSyntheticFixtures.byId("layout_row_rtl"))
    val ltr = renderFixture(LayoutSyntheticFixtures.byId("layout_row_ltr"))

    val rtlFirst = rtl.component(FIRST_CHILD_ID)
    val rtlSecond = rtl.component(SECOND_CHILD_ID)
    val ltrFirst = ltr.component(FIRST_CHILD_ID)
    val ltrSecond = ltr.component(SECOND_CHILD_ID)

    assertThat(rtlFirst.x).isEqualTo(160f)
    assertThat(rtlSecond.x).isEqualTo(100f)
    assertThat(rtlFirst.x).isGreaterThan(rtlSecond.x)

    assertThat(ltrFirst.x).isEqualTo(0f)
    assertThat(ltrSecond.x).isEqualTo(40f)
    assertThat(ltrFirst.x).isLessThan(ltrSecond.x)
  }
}

private data class RenderedFixture(
  val document: CoreDocument,
  val context: ReferenceHeadlessRemoteContext,
  val paintContext: ClipRecordingPaintContext,
) {
  fun component(id: Int): Component =
    requireNotNull(document.getComponent(id)) { "Component $id not found in document" }
}

private fun renderFixture(fixture: SyntheticFixture): RenderedFixture {
  val bytes = fixture.buildBytes()
  val clock = FakeRemoteClock()
  val buffer = RemoteComposeBuffer.fromInputStream(ByteArrayInputStream(bytes))
  val document = CoreDocument(clock)
  document.initFromBuffer(buffer)
  val context = ReferenceHeadlessRemoteContext(clock)
  val paintContext = ClipRecordingPaintContext(context)
  context.setPaintContext(paintContext)
  document.initializeContext(context)
  document.measure(context, 0f, fixture.width.toFloat(), 0f, fixture.height.toFloat())
  document.paint(context, Theme.UNSPECIFIED)
  if (document.rootLayoutComponent?.needsMeasure() == true) {
    document.measure(context, 0f, fixture.width.toFloat(), 0f, fixture.height.toFloat())
    document.paint(context, Theme.UNSPECIFIED)
  }
  return RenderedFixture(document, context, paintContext)
}
