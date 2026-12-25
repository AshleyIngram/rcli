package codes.ingram.rcli.conformance.tier1

import androidx.compose.remote.core.operations.TextMeasure
import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.layout.managers.CoreText
import androidx.compose.remote.core.operations.utilities.AnimatedFloatExpression
import androidx.compose.remote.creation.modifiers.RecordingModifier
import codes.ingram.rcli.conformance.corpus.SyntheticFixtureSupport
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.jupiter.api.Test

/**
 * End-to-end Tier 1 differential regression tests for named-override type switching, same-name
 * multi-type variables, fixed-cell text layout edge cases, and Unicode grapheme width edge cases.
 */
class StateTraceEdgeCaseDifferentialTest {
  @Test
  fun runDocument_overrideTypeSwitchingAndMismatchedOverrides_matchesPlayerWithoutStateLeak() {
    val bytes =
      SyntheticFixtureSupport.buildDocument(160, 80, "overrideTypeSwitch") {
        val nf = addNamedFloat("v_float", 12f)
        addNamedString("v_string", "base_str")
        val derived =
          floatExpression(nf, 2f, AnimatedFloatExpression.MUL, 4f, AnimatedFloatExpression.ADD)
        root {
          canvas(RecordingModifier().componentId(100).size(160, 80)) {
            drawRect(0f, 0f, derived, 16f)
          }
        }
      }
    val metrics = StateTraceRunner.metricsForViewport(160, 80)

    val floatToString =
      runOverrideSteps(
        "override_float_to_string_clear",
        bytes,
        metrics,
        listOf(
          TraceFrameStep(0L, listOf(TraceStepAction.SetOverride("v_float", 10f))),
          TraceFrameStep(16L, listOf(TraceStepAction.SetOverride("v_float", "hello"))),
          TraceFrameStep(33L, listOf(TraceStepAction.ClearOverride("v_float"))),
        ),
      )
    assertThat(floatToString.candidateTraces[0]).contains("=24.0")
    assertThat(floatToString.candidateTraces[1]).contains("=28.0")
    assertThat(floatToString.candidateTraces[1]).doesNotContain("\"hello\"")
    assertThat(floatToString.candidateTraces[2]).contains("=28.0")
    assertThat(floatToString.candidateTraces[2]).doesNotContain("\"hello\"")

    val floatToInt =
      runOverrideSteps(
        "override_float_to_int_clear",
        bytes,
        metrics,
        listOf(
          TraceFrameStep(0L, listOf(TraceStepAction.SetOverride("v_float", 10f))),
          TraceFrameStep(16L, listOf(TraceStepAction.SetOverride("v_float", 99))),
          TraceFrameStep(33L, listOf(TraceStepAction.ClearOverride("v_float"))),
        ),
      )
    assertThat(floatToInt.candidateTraces[1]).contains("=28.0")
    assertThat(floatToInt.candidateTraces[2]).contains("=28.0")

    val stringToFloat =
      runOverrideSteps(
        "override_string_to_float_clear",
        bytes,
        metrics,
        listOf(
          TraceFrameStep(0L, listOf(TraceStepAction.SetOverride("v_string", "abc"))),
          TraceFrameStep(16L, listOf(TraceStepAction.SetOverride("v_string", 10f))),
          TraceFrameStep(33L, listOf(TraceStepAction.ClearOverride("v_string"))),
        ),
      )
    assertThat(stringToFloat.candidateTraces[1]).contains("=\"base_str\"")
    assertThat(stringToFloat.candidateTraces[2]).contains("=\"base_str\"")

    val mismatchedInitial =
      runOverrideSteps(
        "override_mismatched_initial",
        bytes,
        metrics,
        frames = listOf(TraceFrameStep(0L)),
        initialOverrides = mapOf("v_float" to "not_a_float"),
      )
    assertThat(mismatchedInitial.candidateTraces.single()).doesNotContain("\"not_a_float\"")

    val setClearThenMismatched =
      runOverrideSteps(
        "override_set_clear_mismatched",
        bytes,
        metrics,
        listOf(
          TraceFrameStep(0L, listOf(TraceStepAction.SetOverride("v_float", 10f))),
          TraceFrameStep(16L, listOf(TraceStepAction.ClearOverride("v_float"))),
          TraceFrameStep(33L, listOf(TraceStepAction.SetOverride("v_float", "hello"))),
        ),
      )
    assertThat(setClearThenMismatched.candidateTraces[2]).contains("=28.0")
    assertThat(setClearThenMismatched.candidateTraces[2]).doesNotContain("\"hello\"")
  }

  @Test
  fun runDocument_sameNameMultiTypeVariables_routesOverridesIndependently() {
    val bytes =
      SyntheticFixtureSupport.buildDocument(160, 80, "sameNameMultiType") {
        val nf = addNamedFloat("shared", 12f)
        addNamedString("shared", "base_shared")
        val derived = floatExpression(nf, 2f, AnimatedFloatExpression.MUL)
        root {
          canvas(RecordingModifier().componentId(100).size(160, 80)) {
            drawRect(0f, 0f, derived, 16f)
          }
        }
      }

    val result =
      runOverrideSteps(
        fixtureId = "same_name_multi_type_vars",
        bytes = bytes,
        metrics = StateTraceRunner.metricsForViewport(160, 80),
        frames =
          listOf(
            TraceFrameStep(0L),
            TraceFrameStep(16L, listOf(TraceStepAction.SetOverride("shared", 10f))),
            TraceFrameStep(33L, listOf(TraceStepAction.SetOverride("shared", "hello"))),
            TraceFrameStep(50L, listOf(TraceStepAction.ClearOverride("shared"))),
          ),
      )

    assertThat(result.candidateTraces[0]).contains("=24.0")
    assertThat(result.candidateTraces[0]).contains("=\"base_shared\"")
    assertThat(result.candidateTraces[1]).contains("=20.0")
    assertThat(result.candidateTraces[1]).contains("=\"base_shared\"")
    assertThat(result.candidateTraces[2]).contains("=24.0")
    assertThat(result.candidateTraces[2]).contains("=\"hello\"")
    assertThat(result.candidateTraces[3]).contains("=24.0")
    assertThat(result.candidateTraces[3]).contains("=\"base_shared\"")
  }

  @Test
  fun runDocument_lineHeightLoneCrSubCellMultilineEllipsisAndCjkOverflow_matchesStandardProfile() {
    val cases =
      listOf(
        Triple(
          "line_height_mult",
          buildVerticalScrollTextDoc("lineHeightMult", "line1\nline2", 80, 10, mult = 2f),
          "=64.0",
        ),
        Triple(
          "line_height_add",
          buildVerticalScrollTextDoc("lineHeightAdd", "line1\nline2", 80, 10, add = 8f),
          "=48.0",
        ),
        Triple(
          "lone_cr_scroll",
          buildVerticalScrollTextDoc("loneCrScroll", "ab\rcd\nef", 80, 10),
          "=32.0",
        ),
        Triple(
          "sub_cell_width_4px",
          buildVerticalScrollTextDoc("subCellWidth", "hello world", 4, 3),
          "=16.0",
        ),
        Triple(
          "cjk_one_col_visible",
          buildVerticalScrollTextDoc("cjk1ColVis", "漢字", 8, 5, CoreText.OVERFLOW_VISIBLE),
          "=32.0",
        ),
        Triple(
          "multiline_ellipsis_3to2",
          SyntheticFixtureSupport.buildDocument(40, 64, "multilineEllipsis") {
            val t = textCreateId("a\nb\nc")
            root {
              row(RecordingModifier().componentId(100).size(40, 64).horizontalScroll()) {
                text(
                  stringId = t,
                  modifier = RecordingModifier().componentId(101),
                  overflow = CoreText.OVERFLOW_ELLIPSIS,
                  maxLines = 2,
                )
              }
            }
          },
          "=16.0",
        ),
      )

    for ((id, docBytes, expectedToken) in cases) {
      val result =
        StateTraceRunner.runDocument(
          fixtureId = id,
          bytes = docBytes,
          config = StateTraceConfig(frames = listOf(TraceFrameStep(0L))),
        )
      assertWithMessage("Fixture '$id' diverged: ${result.formatSummary()}")
        .that(result.passed)
        .isTrue()
      assertThat(result.candidateTraces.single()).contains(expectedToken)
    }
  }

  @Test
  fun runDocument_unicodeVs15Vs16AndZwjEdgeCases_matchesStandardProfile() {
    val samples =
      listOf(
        "漢\uFE0E" to 16.0f,
        "1\uFE0E\u20E3" to 16.0f,
        "🇺🇸\uFE0E" to 16.0f,
        "©\uFE0F" to 16.0f,
        "®\uFE0F" to 16.0f,
        "❤\u200D❤" to 16.0f,
        "😀\u200D\u200D😀" to 32.0f,
      )
    val measuredIds = ArrayList<Pair<Int, Float>>(samples.size)
    val bytes =
      SyntheticFixtureSupport.buildDocument(200, 120, "unicodeEdgeMeasures") {
        val widths = samples.map { (text, expected) ->
          val w = textMeasure(addText(text), TextMeasure.MEASURE_WIDTH)
          measuredIds.add(Utils.idFromNan(w) to expected)
          w
        }
        root {
          canvas(RecordingModifier().componentId(100).size(200, 120)) {
            widths.forEachIndexed { idx, w -> drawRect(0f, idx * 16f, w, (idx + 1) * 16f) }
          }
        }
      }

    val result =
      StateTraceRunner.runDocument(
        fixtureId = "unicode_vs15_vs16_zwj_edges",
        bytes = bytes,
        config =
          StateTraceConfig(
            metrics = StateTraceRunner.metricsForViewport(200, 120),
            frames = listOf(TraceFrameStep(0L)),
          ),
      )

    assertWithMessage("Unicode edge measures diverged: ${result.formatSummary()}")
      .that(result.passed)
      .isTrue()
    val trace = result.candidateTraces.single()
    for ((varId, expectedWidth) in measuredIds) {
      assertThat(trace).contains("var:$varId=$expectedWidth")
    }
  }

  private fun runOverrideSteps(
    fixtureId: String,
    bytes: ByteArray,
    metrics: TerminalMetrics,
    frames: List<TraceFrameStep>,
    initialOverrides: Map<String, Any> = emptyMap(),
  ): StateTraceResult {
    val result =
      StateTraceRunner.runDocument(
        fixtureId = fixtureId,
        bytes = bytes,
        config =
          StateTraceConfig(
            metrics = metrics,
            initialOverrides = initialOverrides,
            frames = frames,
          ),
      )
    assertWithMessage("Scenario '$fixtureId' failed: ${result.formatSummary()}")
      .that(result.passed)
      .isTrue()
    return result
  }

  private fun buildVerticalScrollTextDoc(
    name: String,
    content: String,
    colWidth: Int,
    maxLines: Int,
    overflow: Int = CoreText.OVERFLOW_CLIP,
    mult: Float = 1f,
    add: Float = 0f,
  ): ByteArray =
    SyntheticFixtureSupport.buildDocument(maxOf(colWidth, 40), 32, name) {
      val t = textCreateId(content)
      root {
        column(RecordingModifier().componentId(100).size(colWidth, 32).verticalScroll()) {
          text(
            textId = t,
            modifier = RecordingModifier().componentId(101).fillMaxWidth(),
            overflow = overflow,
            maxLines = maxLines,
            lineHeightAdd = add,
            lineHeightMultiplier = mult,
          )
        }
      }
    }
}
