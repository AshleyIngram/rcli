package codes.ingram.rcli.core.context

import androidx.compose.remote.core.operations.NamedVariable
import codes.ingram.rcli.core.context.NamedVariableStore.ClearKind
import codes.ingram.rcli.core.context.NamedVariableStore.OverrideValue
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class NamedVariableStoreTest {

  @Test
  fun setOverride_beforeRegistration_appliesWhenVariableRegisters() {
    val store = NamedVariableStore()
    val applied = mutableListOf<Pair<Int, OverrideValue>>()

    store.setOverride("title", OverrideValue.StringValue("Hello")) { id, value ->
      applied.add(id to value)
    }
    store.setOverride("progress", OverrideValue.FloatValue(0.75f)) { id, value ->
      applied.add(id to value)
    }
    store.setOverride("count", OverrideValue.IntValue(7)) { id, value -> applied.add(id to value) }
    store.setOverride("enabled", OverrideValue.BooleanValue(true)) { id, value ->
      applied.add(id to value)
    }
    store.setOverride("accent", OverrideValue.ColorValue(0xFF00FF00.toInt())) { id, value ->
      applied.add(id to value)
    }
    store.setOverride("timestamp", OverrideValue.LongValue(123_456L)) { id, value ->
      applied.add(id to value)
    }
    store.setOverride("payload", OverrideValue.DataValue("raw")) { id, value ->
      applied.add(id to value)
    }

    assertThat(applied).isEmpty()

    store.registerVariable("title", 10, NamedVariable.STRING_TYPE) { id, v -> applied.add(id to v) }
    store.registerVariable("progress", 11, NamedVariable.FLOAT_TYPE) { id, v ->
      applied.add(id to v)
    }
    store.registerVariable("count", 12, NamedVariable.INT_TYPE) { id, v -> applied.add(id to v) }
    store.registerVariable("enabled", 13, NamedVariable.INT_TYPE) { id, v -> applied.add(id to v) }
    store.registerVariable("accent", 14, NamedVariable.COLOR_TYPE) { id, v -> applied.add(id to v) }
    store.registerVariable("timestamp", 15, NamedVariable.LONG_TYPE) { id, v ->
      applied.add(id to v)
    }
    store.registerVariable("payload", 16, NamedVariable.IMAGE_TYPE) { id, v ->
      applied.add(id to v)
    }

    assertThat(applied)
      .containsExactly(
        10 to OverrideValue.StringValue("Hello"),
        11 to OverrideValue.FloatValue(0.75f),
        12 to OverrideValue.IntValue(7),
        13 to OverrideValue.BooleanValue(true),
        14 to OverrideValue.ColorValue(0xFF00FF00.toInt()),
        15 to OverrideValue.LongValue(123_456L),
        16 to OverrideValue.DataValue("raw"),
      )
      .inOrder()
  }

  @Test
  fun setOverride_afterRegistration_appliesImmediatelyAndDeduplicatesIds() {
    val store = NamedVariableStore()
    val applied = mutableListOf<Pair<Int, OverrideValue>>()

    store.registerVariable("speed", 20, NamedVariable.FLOAT_TYPE) { _, _ -> }
    store.registerVariable("speed", 20, NamedVariable.FLOAT_TYPE) { _, _ -> }
    store.registerVariable("speed", 21, NamedVariable.FLOAT_TYPE) { _, _ -> }

    assertThat(store.entriesFor("speed")).hasSize(2)

    store.setOverride("speed", OverrideValue.FloatValue(2.5f)) { id, value ->
      applied.add(id to value)
    }

    assertThat(applied)
      .containsExactly(20 to OverrideValue.FloatValue(2.5f), 21 to OverrideValue.FloatValue(2.5f))
      .inOrder()
  }

  @Test
  fun clearOverride_pendingAndRegistered_clearsBothAndStopsFutureApplication() {
    val store = NamedVariableStore()
    val applied = mutableListOf<Pair<Int, OverrideValue>>()
    val cleared = mutableListOf<Int>()

    // Pending override cleared BEFORE registration must not apply later
    store.setOverride("pendingOnly", OverrideValue.StringValue("stale")) { id, v ->
      applied.add(id to v)
    }
    store.clearOverride("pendingOnly", ClearKind.STRING, { id, v -> applied.add(id to v) }) { id ->
      cleared.add(id)
    }
    store.registerVariable("pendingOnly", 30, NamedVariable.STRING_TYPE) { id, v ->
      applied.add(id to v)
    }

    assertThat(applied).isEmpty()
    assertThat(cleared).isEmpty()
    assertThat(store.hasPendingOverride("pendingOnly")).isFalse()

    // Registered override cleared AFTER registration invokes clearId
    store.registerVariable("active", 31, NamedVariable.INT_TYPE) { _, _ -> }
    store.setOverride("active", OverrideValue.IntValue(42)) { id, v -> applied.add(id to v) }
    store.clearOverride("active", ClearKind.INTEGER, { id, v -> applied.add(id to v) }) { id ->
      cleared.add(id)
    }

    assertThat(cleared).containsExactly(31)
    assertThat(store.hasPendingOverride("active")).isFalse()
  }

  @Test
  fun clearOverride_mismatchedKind_preservesUnrelatedPendingOverride() {
    val store = NamedVariableStore()
    val applied = mutableListOf<Pair<Int, OverrideValue>>()

    store.setOverride("metric", OverrideValue.FloatValue(9.5f)) { _, _ -> }
    store.clearOverride("metric", ClearKind.STRING, { id, v -> applied.add(id to v) }) { _ -> }

    assertThat(store.hasPendingOverride("metric")).isTrue()

    store.registerVariable("metric", 40, NamedVariable.FLOAT_TYPE) { id, v -> applied.add(id to v) }
    assertThat(applied).containsExactly(40 to OverrideValue.FloatValue(9.5f))
  }

  @Test
  fun registerVariable_sameNameDifferentTypes_routesTypedOverrideToMatchingId() {
    val store = NamedVariableStore()
    val applied = mutableListOf<Pair<Int, OverrideValue>>()

    store.registerVariable("shared", 50, NamedVariable.STRING_TYPE) { _, _ -> }
    store.registerVariable("shared", 51, NamedVariable.FLOAT_TYPE) { _, _ -> }

    store.setOverride("shared", OverrideValue.FloatValue(3.25f)) { id, v -> applied.add(id to v) }

    assertThat(applied).containsExactly(51 to OverrideValue.FloatValue(3.25f))
  }

  @Test
  fun clearRegistrations_withPendingOverride_clearsNamesWhilePreservingPending() {
    val store = NamedVariableStore()
    val applied = mutableListOf<Pair<Int, OverrideValue>>()

    store.registerVariable("label", 60, NamedVariable.STRING_TYPE) { _, _ -> }
    store.setOverride("label", OverrideValue.StringValue("Override")) { id, v ->
      applied.add(id to v)
    }

    store.clearRegistrations()
    assertThat(store.entriesFor("label")).isEmpty()
    assertThat(store.hasPendingOverride("label")).isTrue()

    // Re-registering under a new ID after reload re-applies preserved pending override
    applied.clear()
    store.registerVariable("label", 75, NamedVariable.STRING_TYPE) { id, v -> applied.add(id to v) }
    assertThat(applied).containsExactly(75 to OverrideValue.StringValue("Override"))

    store.clearAll()
    assertThat(store.entriesFor("label")).isEmpty()
    assertThat(store.hasPendingOverride("label")).isFalse()
  }

  @Test
  fun registerVariable_preRegisteredConflictingTypeFirst_appliesOnlyToMatchingId() {
    val store = NamedVariableStore()
    val applied = mutableListOf<Pair<Int, OverrideValue>>()

    store.setOverride("shared", OverrideValue.FloatValue(3.25f)) { id, v -> applied.add(id to v) }
    store.registerVariable("shared", 50, NamedVariable.STRING_TYPE) { id, v ->
      applied.add(id to v)
    }
    store.registerVariable("shared", 51, NamedVariable.FLOAT_TYPE) { id, v -> applied.add(id to v) }

    assertThat(applied).containsExactly(51 to OverrideValue.FloatValue(3.25f))
  }

  @Test
  fun clearOverride_postRegistrationMismatchedKind_doesNotInvokeClearIdOrDisturbOverride() {
    val store = NamedVariableStore()
    val applied = mutableListOf<Pair<Int, OverrideValue>>()
    val cleared = mutableListOf<Int>()

    store.registerVariable("metric", 40, NamedVariable.FLOAT_TYPE) { _, _ -> }
    store.setOverride("metric", OverrideValue.FloatValue(9.5f)) { id, v -> applied.add(id to v) }
    store.clearOverride("metric", ClearKind.STRING, { id, v -> applied.add(id to v) }) { id ->
      cleared.add(id)
    }

    assertThat(cleared).isEmpty()
    assertThat(store.hasPendingOverride("metric")).isTrue()

    // Negative control: wrong-typed post-registration setOverride must not route to STRING_TYPE
    applied.clear()
    store.registerVariable("title", 41, NamedVariable.STRING_TYPE) { _, _ -> }
    store.setOverride("title", OverrideValue.FloatValue(1.5f)) { id, v -> applied.add(id to v) }
    assertThat(applied).isEmpty()
  }

  @Test
  fun setOverride_sameNameMultipleTypes_retainsAllSlotsAcrossRegistrationAndReload() {
    val store = NamedVariableStore()
    val applied = mutableListOf<Pair<Int, OverrideValue>>()

    store.setOverride("multi", OverrideValue.StringValue("ovStr")) { id, v -> applied.add(id to v) }
    store.setOverride("multi", OverrideValue.FloatValue(9.25f)) { id, v -> applied.add(id to v) }
    store.setOverride("multi", OverrideValue.IntValue(42)) { id, v -> applied.add(id to v) }
    store.setOverride("multi", OverrideValue.ColorValue(0xFFABCDEF.toInt())) { id, v ->
      applied.add(id to v)
    }
    store.setOverride("multi", OverrideValue.LongValue(999_999L)) { id, v -> applied.add(id to v) }

    store.registerVariable("multi", 50, NamedVariable.STRING_TYPE) { id, v -> applied.add(id to v) }
    store.registerVariable("multi", 51, NamedVariable.FLOAT_TYPE) { id, v -> applied.add(id to v) }
    store.registerVariable("multi", 52, NamedVariable.INT_TYPE) { id, v -> applied.add(id to v) }
    store.registerVariable("multi", 53, NamedVariable.COLOR_TYPE) { id, v -> applied.add(id to v) }
    store.registerVariable("multi", 54, NamedVariable.LONG_TYPE) { id, v -> applied.add(id to v) }

    assertThat(applied)
      .containsExactly(
        50 to OverrideValue.StringValue("ovStr"),
        51 to OverrideValue.FloatValue(9.25f),
        52 to OverrideValue.IntValue(42),
        53 to OverrideValue.ColorValue(0xFFABCDEF.toInt()),
        54 to OverrideValue.LongValue(999_999L),
      )
      .inOrder()

    // Reload after clearRegistrations() must re-apply all 5 slots cleanly
    store.clearRegistrations()
    applied.clear()
    store.registerVariable("multi", 60, NamedVariable.STRING_TYPE) { id, v -> applied.add(id to v) }
    store.registerVariable("multi", 61, NamedVariable.FLOAT_TYPE) { id, v -> applied.add(id to v) }
    store.registerVariable("multi", 62, NamedVariable.INT_TYPE) { id, v -> applied.add(id to v) }
    store.registerVariable("multi", 63, NamedVariable.COLOR_TYPE) { id, v -> applied.add(id to v) }
    store.registerVariable("multi", 64, NamedVariable.LONG_TYPE) { id, v -> applied.add(id to v) }
    assertThat(applied).hasSize(5)

    // Conflicting override type must not clobber existing pending STRING override
    applied.clear()
    store.setOverride("title", OverrideValue.StringValue("KeepMe")) { _, _ -> }
    store.setOverride("title", OverrideValue.FloatValue(77.5f)) { _, _ -> }
    store.registerVariable("title", 70, NamedVariable.STRING_TYPE) { id, v -> applied.add(id to v) }
    assertThat(applied).containsExactly(70 to OverrideValue.StringValue("KeepMe"))

    // Recency order preserved when STRING and DATA both match STRING_TYPE
    applied.clear()
    store.setOverride("recency", OverrideValue.StringValue("s1")) { _, _ -> }
    store.setOverride("recency", OverrideValue.DataValue("d2")) { _, _ -> }
    store.registerVariable("recency", 80, NamedVariable.STRING_TYPE) { id, v ->
      applied.add(id to v)
    }
    store.setOverride("recency", OverrideValue.StringValue("s3")) { _, _ -> }
    store.registerVariable("recency", 81, NamedVariable.STRING_TYPE) { id, v ->
      applied.add(id to v)
    }
    store.registerVariable("recency", 82, NamedVariable.IMAGE_TYPE) { id, v ->
      applied.add(id to v)
    }
    assertThat(applied)
      .containsExactly(
        80 to OverrideValue.DataValue("d2"),
        81 to OverrideValue.StringValue("s3"),
        82 to OverrideValue.DataValue("d2"),
      )
      .inOrder()
  }

  @Test
  fun setAndClearOverride_dataValueWithPrimitiveTypes_excludesPrimitiveVarTypes() {
    val store = NamedVariableStore()
    val applied = mutableListOf<Pair<Int, OverrideValue>>()
    val cleared = mutableListOf<Int>()

    store.registerVariable("item", 60, NamedVariable.FLOAT_TYPE) { _, _ -> }
    store.registerVariable("item", 61, NamedVariable.INT_TYPE) { _, _ -> }
    store.registerVariable("item", 62, NamedVariable.COLOR_TYPE) { _, _ -> }
    store.registerVariable("item", 63, NamedVariable.LONG_TYPE) { _, _ -> }
    store.registerVariable("item", 64, NamedVariable.IMAGE_TYPE) { _, _ -> }
    store.registerVariable("item", 65, NamedVariable.STRING_TYPE) { _, _ -> }

    store.setOverride("item", OverrideValue.FloatValue(9.5f)) { _, _ -> }
    store.setOverride("item", OverrideValue.DataValue("payload")) { id, v -> applied.add(id to v) }

    assertThat(applied)
      .containsExactly(
        64 to OverrideValue.DataValue("payload"),
        65 to OverrideValue.DataValue("payload"),
      )
      .inOrder()

    store.clearOverride("item", ClearKind.DATA, { id, v -> applied.add(id to v) }) { id ->
      cleared.add(id)
    }
    assertThat(cleared).containsExactly(64, 65).inOrder()
    // Pending FLOAT override survives ClearKind.DATA
    assertThat(store.hasPendingOverride("item")).isTrue()
    applied.clear()
    store.registerVariable("item", 66, NamedVariable.FLOAT_TYPE) { id, v -> applied.add(id to v) }
    assertThat(applied).containsExactly(66 to OverrideValue.FloatValue(9.5f))
  }

  @Test
  fun clearOverride_survivingMatchingSlot_reappliesSurvivingInsteadOfClearing() {
    // Cover S1 (data -> clearStr), S2 (str -> data -> clearStr), S3 (data -> str -> clearStr)
    val sequences =
      listOf(
        listOf(OverrideValue.DataValue("data2")),
        listOf(OverrideValue.StringValue("str1"), OverrideValue.DataValue("data2")),
        listOf(OverrideValue.DataValue("data2"), OverrideValue.StringValue("str1")),
      )
    for (overrides in sequences) {
      val store = NamedVariableStore()
      val applied = mutableListOf<Pair<Int, OverrideValue>>()
      val cleared = mutableListOf<Int>()

      store.registerVariable("s", 70, NamedVariable.STRING_TYPE) { _, _ -> }
      for (override in overrides) {
        store.setOverride("s", override) { _, _ -> }
      }
      store.clearOverride("s", ClearKind.STRING, { id, v -> applied.add(id to v) }) { id ->
        cleared.add(id)
      }

      assertThat(cleared).isEmpty()
      assertThat(applied).containsExactly(70 to OverrideValue.DataValue("data2"))

      // Reload after clearRegistrations() must agree with live state
      store.clearRegistrations()
      applied.clear()
      store.registerVariable("s", 71, NamedVariable.STRING_TYPE) { id, v -> applied.add(id to v) }
      assertThat(applied).containsExactly(71 to OverrideValue.DataValue("data2"))
    }
  }
}
