package codes.ingram.rcli.conformance.corpus

import androidx.compose.remote.core.operations.ConditionalOperations
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.utilities.AnimatedFloatExpression.ADD
import androidx.compose.remote.core.operations.utilities.AnimatedFloatExpression.A_DEREF
import androidx.compose.remote.core.operations.utilities.AnimatedFloatExpression.A_LEN
import androidx.compose.remote.core.operations.utilities.AnimatedFloatExpression.CLAMP
import androidx.compose.remote.core.operations.utilities.AnimatedFloatExpression.MUL
import androidx.compose.remote.creation.RemoteComposeWriter.L_ADD
import androidx.compose.remote.creation.RemoteComposeWriter.L_AND
import androidx.compose.remote.creation.RemoteComposeWriter.L_SHL
import androidx.compose.remote.creation.actions.HostAction
import androidx.compose.remote.creation.actions.ValueIntegerChange
import androidx.compose.remote.creation.modifiers.RecordingModifier
import codes.ingram.rcli.conformance.corpus.FixtureCategory.EXPRESSION
import codes.ingram.rcli.conformance.corpus.FixtureCategory.STATE
import codes.ingram.rcli.conformance.corpus.SyntheticFixtureSupport.addPair
import codes.ingram.rcli.conformance.corpus.SyntheticFixtureSupport.buildDocument

/**
 * Programmatic expression, control-flow, collection, override, and action `.rc` fixtures, each
 * paired 1:1 with a symmetric negative control.
 */
object ExpressionAndStateFixtures {
  const val ROOT_CONTAINER_ID: Int = 200
  const val ACTION_TARGET_ID: Int = 201
  const val FLOAT_EXPR_VAR: String = "expr_float_result"
  const val INT_EXPR_VAR: String = "expr_int_result"
  const val COLOR_EXPR_VAR: String = "expr_color_result"
  const val ARRAY_RESULT_VAR: String = "state_array_result"
  const val NAMED_FLOAT_VAR: String = "state_named_float"
  const val NAMED_STRING_VAR: String = "state_named_string"
  const val NAMED_COLOR_VAR: String = "state_named_color"
  const val NAMED_DERIVED_VAR: String = "state_named_derived"
  const val ACTION_COUNTER_VAR: String = "state_action_counter"
  const val HOST_ACTION_NAME: String = "rcli_test_action"

  private val defaultVp = FixtureViewport(200, 120)

  /** Complete ordered catalog of expression and state fixtures with paired negative controls. */
  val all: List<SyntheticFixture> = buildList {
    addNumericAndColorExpressions()
    addControlFlowFixtures()
    addCollectionAndOverrideFixtures()
    addActionPair()
  }

  /** Looks up a fixture by [id], throwing [IllegalArgumentException] if absent. */
  fun byId(id: String): SyntheticFixture =
    requireNotNull(all.firstOrNull { it.id == id }) { "Unknown expression/state fixture: $id" }

  private fun sized(id: Int, w: Int, h: Int) = RecordingModifier().componentId(id).size(w, h)

  private fun s(id: String, desc: String, build: () -> ByteArray) = FixtureSpec(id, desc, build)

  private fun MutableList<SyntheticFixture>.addNumericAndColorExpressions() {
    fun floatDoc(base: Float) =
      buildDocument(200, 120, "floatExpr") {
        val result = floatExpression(0f, 100f, addFloatConstant(base), 2.5f, MUL, 10f, ADD, CLAMP)
        setFloatName(Utils.idFromNan(result), FLOAT_EXPR_VAR)
        root { canvas(sized(ROOT_CONTAINER_ID, 200, 120)) { drawRect(10f, 10f, result, 50f) } }
      }
    fun intDoc(seed: Int) =
      buildDocument(200, 120, "intExpr") {
        val expr = integerExpression(addInteger(seed), 2L, L_SHL, 5L, L_ADD, 0x1FL, L_AND)
        writer.setNamedVariable(
          Utils.idFromLong(expr).toInt(),
          INT_EXPR_VAR,
          NamedVariable.INT_TYPE,
        )
        root { box(sized(ROOT_CONTAINER_ID, 200, 120)) }
      }
    fun colorDoc(tween: Float) =
      buildDocument(200, 120, "colorExpr") {
        val colorId = addColorExpression(0xFF204080.toInt(), 0xFFE08020.toInt(), tween).toInt()
        setColorName(colorId, COLOR_EXPR_VAR)
        root {
          canvas(sized(ROOT_CONTAINER_ID, 200, 120)) {
            writer.rcPaint.setColorId(colorId).commit()
            drawRect(10f, 10f, 110f, 70f)
          }
        }
      }
    addPair(
      EXPRESSION,
      defaultVp,
      s("expr_float_clamped_arithmetic", "Clamped RPN float expression") { floatDoc(50f) },
      s("expr_float_unclamped_control", "Control: unclamped float expr") { floatDoc(20f) },
    )
    addPair(
      EXPRESSION,
      defaultVp,
      s("expr_int_bitwise_arithmetic", "Bitwise int expression (seed=6)") { intDoc(6) },
      s("expr_int_bitwise_control", "Control: int expression (seed=3)") { intDoc(3) },
    )
    addPair(
      EXPRESSION,
      defaultVp,
      s("expr_color_interpolated_low", "Interpolated color tween=0.25") { colorDoc(0.25f) },
      s("expr_color_interpolated_high", "Control: color tween=0.75") { colorDoc(0.75f) },
    )
  }

  private fun MutableList<SyntheticFixture>.addControlFlowFixtures() {
    fun conditionalDoc(lhs: Float, rhs: Float) =
      buildDocument(200, 120, "conditional") {
        val a = addFloatConstant(lhs)
        val b = addFloatConstant(rhs)
        root {
          canvas(sized(ROOT_CONTAINER_ID, 200, 120)) {
            conditionalOperations(ConditionalOperations.TYPE_GT, a, b) {
              drawRect(10f, 10f, 90f, 50f)
            }
          }
        }
      }
    fun loopDoc(iterations: Float) =
      buildDocument(200, 120, "loop") {
        val idxVar = reserveFloatVariable()
        root {
          canvas(sized(ROOT_CONTAINER_ID, 200, 120)) {
            loop(Utils.idFromNan(idxVar), 0f, 1f, iterations) {
              val left = floatExpression(idxVar, 36f, MUL, 8f, ADD)
              drawRect(left, 16f, floatExpression(left, 24f, ADD), 56f)
            }
          }
        }
      }
    addPair(
      EXPRESSION,
      defaultVp,
      s("expr_conditional_branch_taken", "True GT condition draws rect") {
        conditionalDoc(10f, 5f)
      },
      s("expr_conditional_branch_skipped", "Control: false GT skips draw") {
        conditionalDoc(2f, 5f)
      },
    )
    addPair(
      EXPRESSION,
      defaultVp,
      s("expr_loop_four_iterations", "Loop runs 4 iterations") { loopDoc(4f) },
      s("expr_loop_single_iteration", "Control: loop runs 1 iteration") { loopDoc(1f) },
    )
  }

  private fun MutableList<SyntheticFixture>.addCollectionAndOverrideFixtures() {
    fun arrayDoc(values: FloatArray, index: Float) =
      buildDocument(200, 120, "floatArray") {
        val arr = addFloatArray(values)
        val result = floatExpression(arr, index, A_DEREF, arr, A_LEN, ADD)
        setFloatName(Utils.idFromNan(result), ARRAY_RESULT_VAR)
        root { canvas(sized(ROOT_CONTAINER_ID, 200, 120)) { drawRect(0f, 0f, result, 24f) } }
      }
    fun namedDoc(floatVal: Float, stringVal: String, colorVal: Int) =
      buildDocument(200, 120, "namedOverrides") {
        val nf = addNamedFloat(NAMED_FLOAT_VAR, floatVal)
        addNamedString(NAMED_STRING_VAR, stringVal)
        val nc = addNamedColor(NAMED_COLOR_VAR, colorVal)
        val derived = floatExpression(nf, 2f, MUL, 4f, ADD)
        setFloatName(Utils.idFromNan(derived), NAMED_DERIVED_VAR)
        root {
          canvas(sized(ROOT_CONTAINER_ID, 200, 120)) {
            writer.rcPaint.setColorId(nc).commit()
            drawRect(4f, 4f, derived, 44f)
          }
        }
      }
    addPair(
      STATE,
      defaultVp,
      s("state_float_array_lookup", "Array A_DEREF + A_LEN on 4 items") {
        arrayDoc(floatArrayOf(10f, 25f, 40f, 65f), 2f)
      },
      s("state_float_array_control", "Control: 2-item array lookup") {
        arrayDoc(floatArrayOf(5f, 15f), 1f)
      },
    )
    addPair(
      STATE,
      defaultVp,
      s("state_named_overrides_primary", "Named float/string/color primary") {
        namedDoc(12f, "primary", 0xFF1166CC.toInt())
      },
      s("state_named_overrides_baseline", "Control: distinct named defaults") {
        namedDoc(5f, "baseline", 0xFFCC4411.toInt())
      },
    )
  }

  private fun MutableList<SyntheticFixture>.addActionPair() {
    fun actionDoc(interactive: Boolean) =
      buildDocument(200, 120, "clickAction") {
        val counterId = Utils.idFromLong(addNamedInt(ACTION_COUNTER_VAR, 0)).toInt()
        val target =
          sized(ACTION_TARGET_ID, 120, 60).let { base ->
            if (interactive) {
              base.onClick(ValueIntegerChange(counterId, 7), HostAction(HOST_ACTION_NAME))
            } else {
              base
            }
          }
        root { box(sized(ROOT_CONTAINER_ID, 200, 120)) { box(target) } }
      }
    addPair(
      STATE,
      defaultVp,
      s("state_click_action_active", "Click updates counter & host action") { actionDoc(true) },
      s("state_click_action_inert", "Control: identical box without click") { actionDoc(false) },
    )
  }
}
