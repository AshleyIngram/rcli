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
    DATA,
  }

  private val entriesByName: MutableMap<String, MutableList<NamedVariableEntry>> = LinkedHashMap()
  private val pendingOverrides: MutableMap<String, OverrideValue> = LinkedHashMap()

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

    val pending = pendingOverrides[name] ?: return
    if (matchesType(type, pending) || entries.none { matchesType(it.type, pending) }) {
      applyOverride(id, pending)
    }
  }

  fun setOverride(
    name: String,
    override: OverrideValue,
    applyOverride: (Int, OverrideValue) -> Unit,
  ) {
    pendingOverrides[name] = override
    for (id in targetIdsFor(name, override)) {
      applyOverride(id, override)
    }
  }

  fun clearOverride(name: String, kind: ClearKind, clearId: (Int) -> Unit) {
    val pending = pendingOverrides[name]
    if (pending != null && matchesClearKind(pending, kind)) {
      pendingOverrides.remove(name)
    }
    for (id in targetIdsForClear(name, kind)) {
      clearId(id)
    }
  }

  fun entriesFor(name: String): List<NamedVariableEntry> = entriesByName[name]?.toList().orEmpty()

  fun hasPendingOverride(name: String): Boolean = name in pendingOverrides

  fun clearRegistrations() {
    entriesByName.clear()
  }

  fun clearAll() {
    entriesByName.clear()
    pendingOverrides.clear()
  }

  private fun targetIdsFor(name: String, override: OverrideValue): List<Int> {
    val entries = entriesByName[name] ?: return emptyList()
    val matched = entries.filter { matchesType(it.type, override) }
    val targets = matched.ifEmpty { entries }
    return targets.map { it.id }
  }

  private fun targetIdsForClear(name: String, kind: ClearKind): List<Int> {
    val entries = entriesByName[name] ?: return emptyList()
    val expectedType = expectedVarType(kind)
    val matched = if (expectedType != null) entries.filter { it.type == expectedType } else entries
    val targets = matched.ifEmpty { entries }
    return targets.map { it.id }
  }

  private fun matchesType(varType: Int, override: OverrideValue): Boolean =
    when (override) {
      is OverrideValue.StringValue -> varType == NamedVariable.STRING_TYPE
      is OverrideValue.FloatValue -> varType == NamedVariable.FLOAT_TYPE
      is OverrideValue.IntValue,
      is OverrideValue.BooleanValue -> varType == NamedVariable.INT_TYPE
      is OverrideValue.ColorValue -> varType == NamedVariable.COLOR_TYPE
      is OverrideValue.LongValue -> varType == NamedVariable.LONG_TYPE
      is OverrideValue.DataValue -> true
    }

  private fun matchesClearKind(override: OverrideValue, kind: ClearKind): Boolean =
    when (kind) {
      ClearKind.STRING -> override is OverrideValue.StringValue
      ClearKind.FLOAT -> override is OverrideValue.FloatValue
      ClearKind.INTEGER,
      ClearKind.BOOLEAN ->
        override is OverrideValue.IntValue || override is OverrideValue.BooleanValue
      ClearKind.DATA -> override is OverrideValue.DataValue || override is OverrideValue.StringValue
    }

  private fun expectedVarType(kind: ClearKind): Int? =
    when (kind) {
      ClearKind.STRING -> NamedVariable.STRING_TYPE
      ClearKind.FLOAT -> NamedVariable.FLOAT_TYPE
      ClearKind.INTEGER,
      ClearKind.BOOLEAN -> NamedVariable.INT_TYPE
      ClearKind.DATA -> null
    }
}
