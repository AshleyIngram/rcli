package codes.ingram.rcli.conformance.tier2

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.RemoteComposeBuffer
import androidx.compose.remote.core.operations.Theme
import codes.ingram.rcli.conformance.corpus.LayoutSyntheticFixtures
import codes.ingram.rcli.conformance.corpus.LayoutSyntheticFixtures.CONTAINER_ID
import codes.ingram.rcli.conformance.corpus.LayoutSyntheticFixtures.FIRST_CHILD_ID
import codes.ingram.rcli.conformance.corpus.LayoutSyntheticFixtures.SECOND_CHILD_ID
import codes.ingram.rcli.conformance.corpus.SyntheticFixture
import codes.ingram.rcli.conformance.corpus.SyntheticFixtureSupport
import codes.ingram.rcli.conformance.tier1.FakeRemoteClock
import codes.ingram.rcli.conformance.tier1.ReferenceHeadlessRemoteContext
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.util.Locale
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class LayoutTreeDumperTest {
  @Test
  fun dump_modifierOrderingFixtures_producesDistinctCanonicalDumps() {
    val widthFirstDoc = renderWithSkiko(LayoutSyntheticFixtures.byId("modifier_width_then_padding"))
    val paddingFirstDoc =
      renderWithSkiko(LayoutSyntheticFixtures.byId("modifier_padding_then_width"))

    val widthFirstDump = LayoutTreeDumper.dump(widthFirstDoc)
    val paddingFirstDump = LayoutTreeDumper.dump(paddingFirstDoc)

    assertThat(widthFirstDump).isNotEqualTo(paddingFirstDump)
    assertThat(widthFirstDump)
      .contains("  LAYOUT id=$CONTAINER_ID type=BoxLayout x=0.0 y=0.0 w=200.0 h=100.0 vis=VISIBLE")
    assertThat(widthFirstDump)
      .contains(
        "    LAYOUT id=$FIRST_CHILD_ID type=BoxLayout x=0.0 y=0.0 w=140.0 h=40.0 vis=VISIBLE",
      )
    assertThat(paddingFirstDump)
      .contains("  LAYOUT id=$CONTAINER_ID type=BoxLayout x=0.0 y=0.0 w=260.0 h=160.0 vis=VISIBLE")
    assertThat(paddingFirstDump)
      .contains(
        "    LAYOUT id=$FIRST_CHILD_ID type=BoxLayout x=0.0 y=0.0 w=200.0 h=100.0 vis=VISIBLE",
      )

    assertThat(LayoutTreeDumper.diff(widthFirstDoc, widthFirstDoc)).isEmpty()
    val diffs = LayoutTreeDumper.diff(widthFirstDoc, paddingFirstDoc)
    assertThat(diffs).isNotEmpty()
    assertThat(diffs.map { it.kind }).contains(LayoutDiffKind.BOUNDS_EXCEEDED_TOLERANCE)
  }

  @Test
  fun dump_visibilityFixtures_mapsVisibleInvisibleAndGoneStates() {
    val visibleDoc = renderWithSkiko(LayoutSyntheticFixtures.byId("modifier_visibility_visible"))
    val invisibleDoc =
      renderWithSkiko(LayoutSyntheticFixtures.byId("modifier_visibility_invisible"))
    val goneDoc = renderWithSkiko(LayoutSyntheticFixtures.byId("modifier_visibility_gone"))

    val visibleDump = LayoutTreeDumper.dump(visibleDoc)
    val invisibleDump = LayoutTreeDumper.dump(invisibleDoc)
    val goneDump = LayoutTreeDumper.dump(goneDoc)

    assertThat(visibleDump)
      .contains("LAYOUT id=$FIRST_CHILD_ID type=BoxLayout x=0.0 y=0.0 w=60.0 h=40.0 vis=VISIBLE")
    assertThat(visibleDump)
      .contains("LAYOUT id=$SECOND_CHILD_ID type=BoxLayout x=60.0 y=0.0 w=40.0 h=40.0 vis=VISIBLE")

    assertThat(invisibleDump)
      .contains("LAYOUT id=$FIRST_CHILD_ID type=BoxLayout x=0.0 y=0.0 w=60.0 h=40.0 vis=INVISIBLE")
    assertThat(invisibleDump)
      .contains("LAYOUT id=$SECOND_CHILD_ID type=BoxLayout x=60.0 y=0.0 w=40.0 h=40.0 vis=VISIBLE")

    assertThat(goneDump).contains("LAYOUT id=$FIRST_CHILD_ID type=BoxLayout")
    assertThat(goneDump).contains("vis=GONE")
    assertThat(goneDump)
      .contains("LAYOUT id=$SECOND_CHILD_ID type=BoxLayout x=0.0 y=0.0 w=40.0 h=40.0 vis=VISIBLE")

    val visDiffs = LayoutTreeDumper.diff(visibleDoc, invisibleDoc)
    assertThat(visDiffs.map { it.kind }).contains(LayoutDiffKind.VISIBILITY_MISMATCH)
  }

  @Test
  fun format_frenchLocaleAndNegativeZero_usesDotDecimalAndNormalizedZero() {
    val previousLocale = Locale.getDefault()
    Locale.setDefault(Locale.FRANCE)
    try {
      val root =
        LayoutNode(
          id = 1,
          type = "RootLayoutComponent",
          depth = 0,
          x = -0.0f,
          y = -0.01f,
          width = 123.46f,
          height = 67.8f,
          visibility = LayoutVisibility.VISIBLE,
          children =
            listOf(
              LayoutNode(
                id = 2,
                type = "BoxLayout",
                depth = 1,
                x = 12.5f,
                y = -0.0f,
                width = 40.0f,
                height = 20.5f,
                visibility = LayoutVisibility.INVISIBLE,
              ),
            ),
        )
      val formatted = LayoutTreeDumper.format(root)
      assertThat(formatted)
        .isEqualTo(
          "LAYOUT id=1 type=RootLayoutComponent x=0.0 y=0.0 w=123.5 h=67.8 vis=VISIBLE\n" +
            "  LAYOUT id=2 type=BoxLayout x=12.5 y=0.0 w=40.0 h=20.5 vis=INVISIBLE",
        )
      assertThat(formatted).doesNotContain(",")
      assertThat(formatted).doesNotContain("-0.0")
    } finally {
      Locale.setDefault(previousLocale)
    }
  }

  @Test
  fun extractAndDump_documentWithoutLayoutRoot_returnsNullEmptyAndRootDiffs() {
    val bytes =
      SyntheticFixtureSupport.buildDocument(100, 100, "noLayout") { drawRect(0f, 0f, 50f, 50f) }
    val clock = FakeRemoteClock()
    val doc = CoreDocument(clock)
    doc.initFromBuffer(RemoteComposeBuffer.fromInputStream(ByteArrayInputStream(bytes)))

    assertThat(LayoutTreeDumper.extract(doc)).isNull()
    assertThat(LayoutTreeDumper.dump(doc)).isEmpty()
    assertThat(LayoutTreeDumper.format(null)).isEmpty()
    assertThat(LayoutTreeDumper.diff(null, null)).isEmpty()

    val sample = leafNode(id = 1, x = 0f, y = 0f, w = 10f, h = 10f)
    assertThat(LayoutTreeDumper.diff(sample, null).single().kind)
      .isEqualTo(LayoutDiffKind.MISSING_NODE)
    assertThat(LayoutTreeDumper.diff(null, sample).single().kind)
      .isEqualTo(LayoutDiffKind.EXTRA_NODE)
  }

  @Test
  fun diff_boundsToleranceAndNonFiniteValues_reportsExactPassAndFailureCases() {
    val expected = leafNode(id = 1, x = 10f, y = 20f, w = 100f, h = 50f)
    val withinTolerance = leafNode(id = 1, x = 10.5f, y = 19.0f, w = 101.0f, h = 49.5f)
    val beyondTolerance = leafNode(id = 1, x = 11.1f, y = 20f, w = 100f, h = 50f)
    val nanBound = leafNode(id = 1, x = Float.NaN, y = 20f, w = 100f, h = 50f)
    val infBound = leafNode(id = 1, x = 10f, y = Float.POSITIVE_INFINITY, w = 100f, h = 50f)

    assertThat(LayoutTreeDumper.diff(expected, withinTolerance, tolerancePx = 1.0f)).isEmpty()

    val exceeded = LayoutTreeDumper.diff(expected, beyondTolerance, tolerancePx = 1.0f)
    assertThat(exceeded).hasSize(1)
    assertThat(exceeded.single().kind).isEqualTo(LayoutDiffKind.BOUNDS_EXCEEDED_TOLERANCE)
    assertThat(exceeded.single().path).isEqualTo("/")

    val nanDiff = LayoutTreeDumper.diff(expected, nanBound, tolerancePx = 1.0f)
    assertThat(nanDiff).hasSize(1)
    assertThat(nanDiff.single().kind).isEqualTo(LayoutDiffKind.BOUNDS_EXCEEDED_TOLERANCE)

    val infDiff = LayoutTreeDumper.diff(infBound, expected, tolerancePx = 1.0f)
    assertThat(infDiff).hasSize(1)
    assertThat(infDiff.single().kind).isEqualTo(LayoutDiffKind.BOUNDS_EXCEEDED_TOLERANCE)

    assertFailsWith<IllegalArgumentException> {
      LayoutTreeDumper.diff(expected, expected, tolerancePx = -0.1f)
    }
    assertFailsWith<IllegalArgumentException> {
      LayoutTreeDumper.diff(expected, expected, tolerancePx = Float.NaN)
    }
    assertFailsWith<IllegalArgumentException> {
      LayoutTreeDumper.diff(expected, expected, tolerancePx = Float.POSITIVE_INFINITY)
    }
  }

  @Test
  fun diff_structuralAndMetadataDivergence_reportsAllDiffKindsWithPaths() {
    val expected =
      LayoutNode(
        id = 1,
        type = "RootLayoutComponent",
        depth = 0,
        x = 0f,
        y = 0f,
        width = 200f,
        height = 100f,
        visibility = LayoutVisibility.VISIBLE,
        children =
          listOf(
            leafNode(id = 10, x = 0f, y = 0f, w = 50f, h = 50f).copy(depth = 1),
            leafNode(id = 11, x = 50f, y = 0f, w = 50f, h = 50f).copy(depth = 1),
          ),
      )
    val actualMissingChild =
      expected.copy(
        children =
          listOf(
            leafNode(id = 99, x = 0f, y = 0f, w = 50f, h = 50f)
              .copy(type = "RowLayout", depth = 1, visibility = LayoutVisibility.GONE),
          ),
      )

    assertThat(LayoutTreeDumper.diff(expected, expected)).isEmpty()

    val diffs = LayoutTreeDumper.diff(expected, actualMissingChild)
    assertThat(diffs.map { it.path to it.kind })
      .containsExactly(
        "/0" to LayoutDiffKind.ID_MISMATCH,
        "/0" to LayoutDiffKind.TYPE_MISMATCH,
        "/0" to LayoutDiffKind.VISIBILITY_MISMATCH,
        "/1" to LayoutDiffKind.MISSING_NODE,
      )

    val actualExtraChild =
      expected.copy(
        children =
          expected.children +
            leafNode(id = 12, x = 100f, y = 0f, w = 40f, h = 20f)
              .copy(type = "CoreText", depth = 1),
      )
    val extraDiffs = LayoutTreeDumper.diff(expected, actualExtraChild)
    assertThat(extraDiffs).hasSize(1)
    assertThat(extraDiffs.single().path).isEqualTo("/2")
    assertThat(extraDiffs.single().kind).isEqualTo(LayoutDiffKind.EXTRA_NODE)
  }
}

private fun leafNode(id: Int, x: Float, y: Float, w: Float, h: Float): LayoutNode =
  LayoutNode(
    id = id,
    type = "BoxLayout",
    depth = 0,
    x = x,
    y = y,
    width = w,
    height = h,
    visibility = LayoutVisibility.VISIBLE,
  )

private fun renderWithSkiko(fixture: SyntheticFixture): CoreDocument {
  val clock = FakeRemoteClock()
  val buffer = RemoteComposeBuffer.fromInputStream(ByteArrayInputStream(fixture.buildBytes()))
  val document = CoreDocument(clock)
  document.initFromBuffer(buffer)
  val context = ReferenceHeadlessRemoteContext(clock)
  val paintContext = SkikoReferencePaintContext(context)
  context.setPaintContext(paintContext)
  document.initializeContext(context)
  document.measure(context, 0f, fixture.width.toFloat(), 0f, fixture.height.toFloat())
  document.paint(context, Theme.UNSPECIFIED)
  if (document.rootLayoutComponent?.needsMeasure() == true) {
    document.measure(context, 0f, fixture.width.toFloat(), 0f, fixture.height.toFloat())
    document.paint(context, Theme.UNSPECIFIED)
  }
  return document
}
