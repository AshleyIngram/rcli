package codes.ingram.rcli.conformance.corpus

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.RemoteComposeBuffer
import androidx.compose.remote.core.operations.Theme
import androidx.compose.remote.core.operations.layout.managers.CoreText
import codes.ingram.rcli.conformance.corpus.CanvasAndThemeFixtures.TEXT_COMPONENT_ID
import codes.ingram.rcli.conformance.corpus.CanvasAndThemeFixtures.THEMED_COLOR_VAR
import codes.ingram.rcli.conformance.corpus.ExpressionAndStateFixtures.ACTION_COUNTER_VAR
import codes.ingram.rcli.conformance.corpus.ExpressionAndStateFixtures.ARRAY_RESULT_VAR
import codes.ingram.rcli.conformance.corpus.ExpressionAndStateFixtures.COLOR_EXPR_VAR
import codes.ingram.rcli.conformance.corpus.ExpressionAndStateFixtures.FLOAT_EXPR_VAR
import codes.ingram.rcli.conformance.corpus.ExpressionAndStateFixtures.HOST_ACTION_NAME
import codes.ingram.rcli.conformance.corpus.ExpressionAndStateFixtures.INT_EXPR_VAR
import codes.ingram.rcli.conformance.corpus.ExpressionAndStateFixtures.NAMED_COLOR_VAR
import codes.ingram.rcli.conformance.corpus.ExpressionAndStateFixtures.NAMED_DERIVED_VAR
import codes.ingram.rcli.conformance.corpus.ExpressionAndStateFixtures.NAMED_FLOAT_VAR
import codes.ingram.rcli.conformance.corpus.ExpressionAndStateFixtures.NAMED_STRING_VAR
import codes.ingram.rcli.conformance.tier1.FakeRemoteClock
import codes.ingram.rcli.conformance.tier1.ReferenceHeadlessRemoteContext
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class SyntheticFixtureCatalogTest {
  @Test
  fun catalog_globalInvariants_coversAllCategoriesWithSymmetricPairs() {
    val all = SyntheticFixtureCatalog.all
    assertThat(all.size).isAtLeast(45)
    assertThat(all).hasSize(56)
    assertThat(all.map { it.id }.toSet()).hasSize(all.size)

    for (category in FixtureCategory.entries) {
      assertThat(SyntheticFixtureCatalog.byCategory(category)).isNotEmpty()
    }

    val pairs = SyntheticFixtureCatalog.pairs()
    assertThat(pairs).hasSize(28)
    for ((positive, negative) in pairs) {
      assertThat(positive.polarity).isEqualTo(FixturePolarity.POSITIVE)
      assertThat(negative.polarity).isEqualTo(FixturePolarity.NEGATIVE_CONTROL)
      assertThat(positive.pairedControlId).isEqualTo(negative.id)
      assertThat(negative.pairedControlId).isEqualTo(positive.id)
      assertThat(positive.category).isEqualTo(negative.category)
      assertThat(SyntheticFixtureCatalog.byId(positive.id)).isSameInstanceAs(positive)
      assertThat(SyntheticFixtureCatalog.byId(negative.id)).isSameInstanceAs(negative)
    }

    // Negative controls: unknown IDs fail cleanly across all catalogs.
    assertFailsWith<IllegalArgumentException> { SyntheticFixtureCatalog.byId("missing_id") }
    assertFailsWith<IllegalArgumentException> { ExpressionAndStateFixtures.byId("missing_id") }
    assertFailsWith<IllegalArgumentException> { CanvasAndThemeFixtures.byId("missing_id") }
  }

  @Test
  fun all_inflateMeasureAndPaint_matchesViewportDimensionsAndIsDeterministic() {
    for (fixture in SyntheticFixtureCatalog.all) {
      val bytes1 = fixture.buildBytes()
      val bytes2 = fixture.buildBytes()
      assertThat(bytes1).isNotEmpty()
      assertThat(bytes1).isEqualTo(bytes2)

      val rendered = executeFixture(fixture)
      assertThat(rendered.document.width).isEqualTo(fixture.width)
      assertThat(rendered.document.height).isEqualTo(fixture.height)
      assertThat(rendered.document.rootLayoutComponent).isNotNull()
    }
  }

  @Test
  fun floatExpressionFixtures_clampedVsUnclamped_divergesEvaluatedValueAndRect() {
    val clamped = executeFixture(SyntheticFixtureCatalog.byId("expr_float_clamped_arithmetic"))
    val unclamped = executeFixture(SyntheticFixtureCatalog.byId("expr_float_unclamped_control"))

    val clampedVal = clamped.context.getFloat(clamped.varId(FLOAT_EXPR_VAR))
    val unclampedVal = unclamped.context.getFloat(unclamped.varId(FLOAT_EXPR_VAR))

    assertThat(clampedVal).isEqualTo(100f)
    assertThat(unclampedVal).isEqualTo(60f)
    assertThat(clamped.paintContext.rects.single().right).isEqualTo(100f)
    assertThat(unclamped.paintContext.rects.single().right).isEqualTo(60f)
  }

  @Test
  fun intExpressionFixtures_seedSixVsSeedThree_divergesBitwiseResult() {
    val positive = executeFixture(SyntheticFixtureCatalog.byId("expr_int_bitwise_arithmetic"))
    val control = executeFixture(SyntheticFixtureCatalog.byId("expr_int_bitwise_control"))

    assertThat(positive.context.getInteger(positive.varId(INT_EXPR_VAR))).isEqualTo(29)
    assertThat(control.context.getInteger(control.varId(INT_EXPR_VAR))).isEqualTo(17)
  }

  @Test
  fun colorExpressionFixtures_lowVsHighTween_divergesInterpolatedArgb() {
    val low = executeFixture(SyntheticFixtureCatalog.byId("expr_color_interpolated_low"))
    val high = executeFixture(SyntheticFixtureCatalog.byId("expr_color_interpolated_high"))

    val lowColor = low.context.getColor(low.varId(COLOR_EXPR_VAR))
    val highColor = high.context.getColor(high.varId(COLOR_EXPR_VAR))

    assertThat(lowColor).isNotEqualTo(highColor)
    assertThat(lowColor).isNotEqualTo(0)
    assertThat(highColor).isNotEqualTo(0)
    assertThat(low.paintContext.rects.single().color).isEqualTo(lowColor)
    assertThat(high.paintContext.rects.single().color).isEqualTo(highColor)
  }

  @Test
  fun conditionalFixtures_trueVsFalseCondition_divergesExecutedDrawCount() {
    val taken = executeFixture(SyntheticFixtureCatalog.byId("expr_conditional_branch_taken"))
    val skipped = executeFixture(SyntheticFixtureCatalog.byId("expr_conditional_branch_skipped"))

    assertThat(taken.paintContext.rects).hasSize(1)
    assertThat(taken.paintContext.rects.single().right).isEqualTo(90f)
    assertThat(skipped.paintContext.rects).isEmpty()
  }

  @Test
  fun loopFixtures_fourVsSingleIteration_divergesEmittedRectCountAndPositions() {
    val four = executeFixture(SyntheticFixtureCatalog.byId("expr_loop_four_iterations"))
    val single = executeFixture(SyntheticFixtureCatalog.byId("expr_loop_single_iteration"))

    assertThat(four.paintContext.rects.map { it.left })
      .containsExactly(8f, 44f, 80f, 116f)
      .inOrder()
    assertThat(single.paintContext.rects.map { it.left }).containsExactly(8f)
  }

  @Test
  fun floatArrayFixtures_fourItemsVsTwoItems_divergesDerefAndLengthExpression() {
    val positive = executeFixture(SyntheticFixtureCatalog.byId("state_float_array_lookup"))
    val control = executeFixture(SyntheticFixtureCatalog.byId("state_float_array_control"))

    assertThat(positive.context.getFloat(positive.varId(ARRAY_RESULT_VAR))).isEqualTo(44f)
    assertThat(control.context.getFloat(control.varId(ARRAY_RESULT_VAR))).isEqualTo(17f)
  }

  @Test
  fun namedOverrideFixtures_baselineAndLiveOverrides_mutatesValuesAndDerivedExpression() {
    val primary = executeFixture(SyntheticFixtureCatalog.byId("state_named_overrides_primary"))
    val baseline = executeFixture(SyntheticFixtureCatalog.byId("state_named_overrides_baseline"))

    assertThat(primary.context.getFloat(primary.varId(NAMED_FLOAT_VAR))).isEqualTo(12f)
    assertThat(primary.context.getText(primary.varId(NAMED_STRING_VAR))).isEqualTo("primary")
    assertThat(primary.context.getColor(primary.varId(NAMED_COLOR_VAR)))
      .isEqualTo(0xFF1166CC.toInt())
    assertThat(primary.context.getFloat(primary.varId(NAMED_DERIVED_VAR))).isEqualTo(28f)

    assertThat(baseline.context.getFloat(baseline.varId(NAMED_FLOAT_VAR))).isEqualTo(5f)
    assertThat(baseline.context.getText(baseline.varId(NAMED_STRING_VAR))).isEqualTo("baseline")
    assertThat(baseline.context.getColor(baseline.varId(NAMED_COLOR_VAR)))
      .isEqualTo(0xFFCC4411.toInt())
    assertThat(baseline.context.getFloat(baseline.varId(NAMED_DERIVED_VAR))).isEqualTo(14f)

    // Live overrides mutate all three named types and propagate into the dependent expression.
    primary.context.setNamedFloatOverride(NAMED_FLOAT_VAR, 30f)
    primary.context.setNamedStringOverride(NAMED_STRING_VAR, "overridden")
    primary.context.setNamedColorOverride(NAMED_COLOR_VAR, 0xFF00AA55.toInt())
    primary.document.paint(primary.context, Theme.UNSPECIFIED)

    assertThat(primary.context.getFloat(primary.varId(NAMED_FLOAT_VAR))).isEqualTo(30f)
    assertThat(primary.context.getText(primary.varId(NAMED_STRING_VAR))).isEqualTo("overridden")
    assertThat(primary.context.getColor(primary.varId(NAMED_COLOR_VAR)))
      .isEqualTo(0xFF00AA55.toInt())
    assertThat(primary.context.getFloat(primary.varId(NAMED_DERIVED_VAR))).isEqualTo(64f)
  }

  @Test
  fun actionFixtures_clickInsideOutsideAndInertControl_divergesStateAndHostAction() {
    val active = executeFixture(SyntheticFixtureCatalog.byId("state_click_action_active"))
    val inert = executeFixture(SyntheticFixtureCatalog.byId("state_click_action_inert"))

    // Negative control 1: clicking outside the 120x60 target box does not trigger.
    assertThat(active.document.onClick(active.context, 180f, 100f)).isFalse()
    assertThat(active.context.getInteger(active.varId(ACTION_COUNTER_VAR))).isEqualTo(0)
    assertThat(active.context.recordedNamedActions).isEmpty()

    // Positive: clicking inside the target box mutates state and invokes the host action.
    assertThat(active.document.onClick(active.context, 60f, 30f)).isTrue()
    assertThat(active.context.getInteger(active.varId(ACTION_COUNTER_VAR))).isEqualTo(7)
    assertThat(active.context.recordedNamedActions.map { it.name })
      .containsExactly(HOST_ACTION_NAME)

    // Negative control 2: inert fixture has identical bounds but no click actions.
    assertThat(inert.document.onClick(inert.context, 60f, 30f)).isFalse()
    assertThat(inert.context.getInteger(inert.varId(ACTION_COUNTER_VAR))).isEqualTo(0)
    assertThat(inert.context.recordedNamedActions).isEmpty()
  }

  @Test
  fun textOverflowFixtures_ellipsisVsClip_divergesCoreTextAndLayoutComplexTextParams() {
    val ellipsis =
      executeFixture(SyntheticFixtureCatalog.byId("text_overflow_ellipsis_single_line"))
    val clip = executeFixture(SyntheticFixtureCatalog.byId("text_overflow_clip_multi_line"))

    val ellipsisText = ellipsis.document.getComponent(TEXT_COMPONENT_ID) as CoreText
    val clipText = clip.document.getComponent(TEXT_COMPONENT_ID) as CoreText

    assertThat(ellipsisText.overflow).isEqualTo(CoreText.OVERFLOW_ELLIPSIS)
    assertThat(ellipsisText.maxLines).isEqualTo(1)
    assertThat(clipText.overflow).isEqualTo(CoreText.OVERFLOW_CLIP)
    assertThat(clipText.maxLines).isEqualTo(3)

    val ellipsisCall = ellipsis.paintContext.complexTextCalls.last()
    val clipCall = clip.paintContext.complexTextCalls.last()
    assertThat(ellipsisCall.overflow).isEqualTo(CoreText.OVERFLOW_ELLIPSIS)
    assertThat(ellipsisCall.maxLines).isEqualTo(1)
    assertThat(clipCall.overflow).isEqualTo(CoreText.OVERFLOW_CLIP)
    assertThat(clipCall.maxLines).isEqualTo(3)
  }

  @Test
  fun textAlignFixtures_centerVsLeft_divergesAlignmentAndDrawnXOffset() {
    val centered = executeFixture(SyntheticFixtureCatalog.byId("text_align_center"))
    val left = executeFixture(SyntheticFixtureCatalog.byId("text_align_left"))

    val centeredText = centered.document.getComponent(TEXT_COMPONENT_ID) as CoreText
    val leftText = left.document.getComponent(TEXT_COMPONENT_ID) as CoreText

    assertThat(centeredText.textAlignValue).isEqualTo(CoreText.TEXT_ALIGN_CENTER)
    assertThat(leftText.textAlignValue).isEqualTo(CoreText.TEXT_ALIGN_LEFT)

    val centeredX =
      centered.paintContext.textRuns.lastOrNull()?.effectiveX
        ?: centered.paintContext.complexTextDraws.last().translateX
    val leftX =
      left.paintContext.textRuns.lastOrNull()?.effectiveX
        ?: left.paintContext.complexTextDraws.last().translateX
    assertThat(centeredX).isGreaterThan(leftX)
  }

  @Test
  fun canvasShapeFixtures_fullPrimitivesVsCompactControl_divergesRecordedDraws() {
    val full = executeFixture(SyntheticFixtureCatalog.byId("canvas_shapes_primitives"))
    val compact = executeFixture(SyntheticFixtureCatalog.byId("canvas_shapes_compact_control"))

    assertThat(full.paintContext.rects).hasSize(1)
    assertThat(full.paintContext.roundRects).hasSize(1)
    assertThat(full.paintContext.circles).hasSize(1)
    assertThat(full.paintContext.lines).hasSize(1)
    assertThat(full.paintContext.ovals).hasSize(1)
    assertThat(full.paintContext.arcs).hasSize(1)
    assertThat(full.paintContext.sectors).hasSize(1)

    assertThat(compact.paintContext.rects).hasSize(1)
    assertThat(compact.paintContext.circles).hasSize(1)
    assertThat(compact.paintContext.roundRects).isEmpty()
    assertThat(compact.paintContext.lines).isEmpty()
    assertThat(compact.paintContext.ovals).isEmpty()
    assertThat(compact.paintContext.arcs).isEmpty()
    assertThat(compact.paintContext.sectors).isEmpty()
    assertThat(compact.paintContext.rects.single()).isNotEqualTo(full.paintContext.rects.single())
    assertThat(compact.paintContext.circles.single())
      .isNotEqualTo(full.paintContext.circles.single())
  }

  @Test
  fun canvasPathFixtures_closedTriangleVsOpenPolyline_divergesPathDataAndDrawCalls() {
    val closed = executeFixture(SyntheticFixtureCatalog.byId("canvas_path_triangle_closed"))
    val open = executeFixture(SyntheticFixtureCatalog.byId("canvas_path_polyline_open"))

    val closedDraw = closed.paintContext.pathDraws.single()
    val openDraw = open.paintContext.pathDraws.single()
    val closedData = requireNotNull(closed.context.getPathData(closedDraw.id))
    val openData = requireNotNull(open.context.getPathData(openDraw.id))

    assertThat(closedData.toList()).isNotEqualTo(openData.toList())
    assertThat(closedData.size).isGreaterThan(openData.size)
  }

  @Test
  fun themeFixtures_darkVsLightAndStaticControl_divergesThemedDrawsAndColors() {
    val adaptiveFixture = SyntheticFixtureCatalog.byId("theme_dark_light_adaptive")
    val staticFixture = SyntheticFixtureCatalog.byId("theme_unthemed_static_control")

    val adaptiveDark = executeFixture(adaptiveFixture, Theme.DARK)
    val adaptiveLight = executeFixture(adaptiveFixture, Theme.LIGHT)
    val staticDark = executeFixture(staticFixture, Theme.DARK)
    val staticLight = executeFixture(staticFixture, Theme.LIGHT)

    // Positive: adaptive fixture diverges between Theme.DARK and Theme.LIGHT.
    val darkRect = adaptiveDark.paintContext.rects.single()
    val lightRect = adaptiveLight.paintContext.rects.single()
    assertThat(darkRect).isNotEqualTo(lightRect)
    assertThat(darkRect.left).isEqualTo(10f)
    assertThat(lightRect.left).isEqualTo(120f)
    assertThat(darkRect.color).isEqualTo(0xFF102030.toInt())
    assertThat(lightRect.color).isEqualTo(0xFFF0E0D0.toInt())
    assertThat(adaptiveDark.context.getColor(adaptiveDark.varId(THEMED_COLOR_VAR)))
      .isEqualTo(0xFF102030.toInt())
    assertThat(adaptiveLight.context.getColor(adaptiveLight.varId(THEMED_COLOR_VAR)))
      .isEqualTo(0xFFF0E0D0.toInt())

    // Negative control: static fixture is identical across Theme.DARK and Theme.LIGHT,
    // and differs from the adaptive fixture under both themes.
    assertThat(staticDark.paintContext.rects).isEqualTo(staticLight.paintContext.rects)
    assertThat(staticDark.paintContext.rects.single().left).isEqualTo(40f)
    assertThat(staticDark.paintContext.rects.single().color).isEqualTo(0xFF666666.toInt())
    assertThat(staticDark.context.getColor(staticDark.varId(THEMED_COLOR_VAR)))
      .isEqualTo(0xFF666666.toInt())
    assertThat(staticLight.context.getColor(staticLight.varId(THEMED_COLOR_VAR)))
      .isEqualTo(0xFF666666.toInt())
  }
}

private data class ExecutedFixture(
  val document: CoreDocument,
  val context: ReferenceHeadlessRemoteContext,
  val paintContext: RecordingPaintContext,
) {
  fun varId(name: String): Int =
    requireNotNull(context.namedVariables[name]) {
        "Named variable '$name' not found; registered=${context.namedVariables.keys}"
      }
      .id
}

private fun executeFixture(
  fixture: SyntheticFixture,
  theme: Int = Theme.UNSPECIFIED,
): ExecutedFixture {
  val clock = FakeRemoteClock()
  val buffer = RemoteComposeBuffer.fromInputStream(ByteArrayInputStream(fixture.buildBytes()))
  val document = CoreDocument(clock)
  document.initFromBuffer(buffer)
  val context = ReferenceHeadlessRemoteContext(clock)
  val paintContext = RecordingPaintContext(context)
  context.setPaintContext(paintContext)
  document.initializeContext(context)
  document.measure(context, 0f, fixture.width.toFloat(), 0f, fixture.height.toFloat())
  document.paint(context, theme)
  if (document.rootLayoutComponent?.needsMeasure() == true) {
    document.measure(context, 0f, fixture.width.toFloat(), 0f, fixture.height.toFloat())
    document.paint(context, theme)
  }
  return ExecutedFixture(document, context, paintContext)
}
