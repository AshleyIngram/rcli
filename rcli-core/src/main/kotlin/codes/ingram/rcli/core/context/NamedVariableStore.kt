package codes.ingram.rcli.core.context

import androidx.compose.remote.core.operations.NamedVariable

/**
 * Tracks RemoteCompose named variable registrations (`name -> [(id, type)]`) and host-configured
 * typed overrides so overrides work regardless of whether they are set before or after
 * [registerVariable] is invoked during document initialization.
 *
 * Calling [clearRegistrations] resets only the document-scoped `name -> (id, type)` registrations
 * while preserving host-configured pending overrides. This ensures overrides set prior to
 * `CoreDocument.initializeContext(context)` survive its initial `clearVariables()` call and are
 * applied immediately once `NamedVariable` operations execute.
 */
internal class NamedVariableStore {
  internal data class NamedVariableEntry(val id: Int, val type: Int)

  internal sealed interface OverrideValue {
    data class StringValue(val value: String) : OverrideValue

    data class FloatValue(val value: Float) : OverrideValue

    data class IntValue(val value: Int) : OverrideValue

    data class BooleanValue(val value: Boolean) : OverrideValue

    data class ColorValue(val value: Int) : OverrideValue

    data class LongValue(val value: Long) : OverrideValue

    data class DataValue(val value: Any) : OverrideValue
  }

  internal enum class ClearKind {
    STRING,
    FLOAT,
    INTEGER,
    BOOLEAN,
    COLOR,
    LONG,
    DATA,
  }

  private enum class OverrideSlot {
    STRING,
    FLOAT,
    INT_OR_BOOL,
    COLOR,
    LONG,
    DATA,
  }

  private val entriesByName: MutableMap<String, MutableList<NamedVariableEntry>> = LinkedHashMap()
  private val pendingOverrides: MutableMap<String, LinkedHashMap<OverrideSlot, OverrideValue>> =
    LinkedHashMap()

  fun registerVariable(
    name: String,
    id: Int,
    type: Int,
    applyOverride: (Int, OverrideValue) -> Unit,
  ) {
    val entries = entriesByName.getOrPut(name) { ArrayList() }
    val existingIndex = entries.indexOfFirst { it.id == id }
    if (existingIndex >= 0) {
      entries[existingIndex] = NamedVariableEntry(id, type)
    } else {
      entries.add(NamedVariableEntry(id, type))
    }

    val pending = pendingOverrides[name]?.values?.lastOrNull { matchesType(type, it) } ?: return
    applyOverride(id, pending)
  }

  fun setOverride(
    name: String,
    override: OverrideValue,
    applyOverride: (Int, OverrideValue) -> Unit,
  ) {
    val slots = pendingOverrides.getOrPut(name) { LinkedHashMap() }
    val slot = slotFor(override)
    slots.remove(slot)
    slots[slot] = override
    for (id in targetIdsFor(name, override)) {
      applyOverride(id, override)
    }
  }

  fun clearOverride(
    name: String,
    kind: ClearKind,
    applyOverride: (Int, OverrideValue) -> Unit,
    clearId: (Int) -> Unit,
  ) {
    val slots = pendingOverrides[name]
    if (slots != null) {
      slots.entries.removeAll { matchesClearKind(it.value, kind) }
      if (slots.isEmpty()) {
        pendingOverrides.remove(name)
      }
    }
    for (entry in targetEntriesForClear(name, kind)) {
      val surviving = pendingOverrides[name]?.values?.lastOrNull { matchesType(entry.type, it) }
      if (surviving != null) {
        applyOverride(entry.id, surviving)
      } else {
        clearId(entry.id)
      }
    }
  }

  fun reapplyPendingColorOverrides(applyOverride: (Int, OverrideValue) -> Unit) {
    for ((name, slots) in pendingOverrides) {
      val colorOverride = slots[OverrideSlot.COLOR] ?: continue
      for (id in targetIdsFor(name, colorOverride)) {
        applyOverride(id, colorOverride)
      }
    }
  }

  fun hasPendingColorOverride(name: String): Boolean =
    pendingOverrides[name]?.containsKey(OverrideSlot.COLOR) == true

  fun overriddenColorIds(): Set<Int> {
    val ids = HashSet<Int>()
    for ((name, slots) in pendingOverrides) {
      val colorOverride = slots[OverrideSlot.COLOR] ?: continue
      ids.addAll(targetIdsFor(name, colorOverride))
    }
    return ids
  }

  fun entriesFor(name: String): List<NamedVariableEntry> = entriesByName[name]?.toList().orEmpty()

  fun hasPendingOverride(name: String): Boolean = pendingOverrides[name]?.isNotEmpty() == true

  fun clearRegistrations() {
    entriesByName.clear()
  }

  fun clearAll() {
    entriesByName.clear()
    pendingOverrides.clear()
  }

  private fun targetIdsFor(name: String, override: OverrideValue): List<Int> {
    val entries = entriesByName[name] ?: return emptyList()
    return entries.filter { matchesType(it.type, override) }.map { it.id }
  }

  private fun targetEntriesForClear(name: String, kind: ClearKind): List<NamedVariableEntry> {
    val entries = entriesByName[name] ?: return emptyList()
    return entries.filter { matchesClearVarType(it.type, kind) }
  }

  private fun slotFor(override: OverrideValue): OverrideSlot =
    when (override) {
      is OverrideValue.StringValue -> OverrideSlot.STRING
      is OverrideValue.FloatValue -> OverrideSlot.FLOAT
      is OverrideValue.IntValue,
      is OverrideValue.BooleanValue -> OverrideSlot.INT_OR_BOOL
      is OverrideValue.ColorValue -> OverrideSlot.COLOR
      is OverrideValue.LongValue -> OverrideSlot.LONG
      is OverrideValue.DataValue -> OverrideSlot.DATA
    }

  private fun matchesType(varType: Int, override: OverrideValue): Boolean =
    when (override) {
      is OverrideValue.StringValue -> varType == NamedVariable.STRING_TYPE
      is OverrideValue.FloatValue -> varType == NamedVariable.FLOAT_TYPE
      is OverrideValue.IntValue,
      is OverrideValue.BooleanValue -> varType == NamedVariable.INT_TYPE
      is OverrideValue.ColorValue -> varType == NamedVariable.COLOR_TYPE
      is OverrideValue.LongValue -> varType == NamedVariable.LONG_TYPE
      is OverrideValue.DataValue -> !isPrimitiveVarType(varType)
    }

  private fun matchesClearKind(override: OverrideValue, kind: ClearKind): Boolean =
    when (kind) {
      ClearKind.STRING -> override is OverrideValue.StringValue
      ClearKind.FLOAT -> override is OverrideValue.FloatValue
      ClearKind.INTEGER,
      ClearKind.BOOLEAN ->
        override is OverrideValue.IntValue || override is OverrideValue.BooleanValue
      ClearKind.COLOR -> override is OverrideValue.ColorValue
      ClearKind.LONG -> override is OverrideValue.LongValue
      ClearKind.DATA -> override is OverrideValue.DataValue || override is OverrideValue.StringValue
    }

  private fun matchesClearVarType(varType: Int, kind: ClearKind): Boolean =
    when (kind) {
      ClearKind.STRING -> varType == NamedVariable.STRING_TYPE
      ClearKind.FLOAT -> varType == NamedVariable.FLOAT_TYPE
      ClearKind.INTEGER,
      ClearKind.BOOLEAN -> varType == NamedVariable.INT_TYPE
      ClearKind.COLOR -> varType == NamedVariable.COLOR_TYPE
      ClearKind.LONG -> varType == NamedVariable.LONG_TYPE
      ClearKind.DATA -> !isPrimitiveVarType(varType)
    }

  private fun isPrimitiveVarType(varType: Int): Boolean =
    varType == NamedVariable.FLOAT_TYPE ||
      varType == NamedVariable.INT_TYPE ||
      varType == NamedVariable.COLOR_TYPE ||
      varType == NamedVariable.LONG_TYPE
}
