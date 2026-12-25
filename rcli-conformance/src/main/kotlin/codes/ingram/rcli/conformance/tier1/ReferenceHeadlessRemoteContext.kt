// RemoteContext declares 42 abstract methods that must be overridden.
@file:Suppress("TooManyFunctions")

package codes.ingram.rcli.conformance.tier1

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.RemoteClock
import androidx.compose.remote.core.RemoteComposeState
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.VariableSupport
import androidx.compose.remote.core.operations.FloatExpression
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.operations.ShaderData
import androidx.compose.remote.core.operations.utilities.ArrayAccess
import androidx.compose.remote.core.operations.utilities.DataMap
import androidx.compose.remote.core.operations.utilities.IntMap
import androidx.compose.remote.core.types.LongConstant
import java.util.TreeMap

/**
 * Faithful headless [RemoteContext] oracle for Tier 1 state-trace differential testing.
 *
 * Delegates all 42 abstract [RemoteContext] methods plus [markVariableDirty], [getListeners], and
 * [clearVariables] directly to [mRemoteComposeState], fixing all four known upstream
 * `MockRemoteContext` bugs (`overrideFloat`, `putObject`, `listensTo`, and `addCollection`).
 */
class ReferenceHeadlessRemoteContext
@JvmOverloads
constructor(
  clock: RemoteClock = FakeRemoteClock(),
  private val onHostAction: (RecordedHostAction) -> Unit = {},
  private val onNamedAction: (RecordedNamedAction) -> Unit = {},
  private val onHaptic: (Int) -> Unit = {},
) : RemoteContext(clock) {
  private enum class NumericKind {
    FLOAT,
    INT,
    LONG,
  }

  private sealed interface PendingOverride {
    data class ColorValue(val color: Int) : PendingOverride

    data class StringValue(val value: String) : PendingOverride

    data class IntValue(val value: Int) : PendingOverride

    data class FloatValue(val value: Float) : PendingOverride

    data class LongValue(val value: Long) : PendingOverride

    data class DataValue(val value: Any) : PendingOverride
  }

  private enum class OverrideSlot {
    STRING,
    FLOAT,
    INT_OR_BOOL,
    COLOR,
    LONG,
    DATA,
  }

  private enum class ClearKind {
    STRING,
    FLOAT,
    INTEGER,
    DATA,
  }

  private val namedVariablesByName = LinkedHashMap<String, NamedVariableEntry>()
  private val namedVariableEntriesByName = LinkedHashMap<String, MutableList<NamedVariableEntry>>()
  private val entryOwnerById = LinkedHashMap<Int, String>()
  private val variableNamesById = LinkedHashMap<Int, String>()
  private val pendingOverrides =
    LinkedHashMap<String, LinkedHashMap<OverrideSlot, PendingOverride>>()
  private val numericVarKinds = LinkedHashMap<Int, NumericKind>()
  private val textIds = LinkedHashSet<Int>()
  private val colorIds = LinkedHashSet<Int>()
  private val dataIds = LinkedHashSet<Int>()
  private val lastLoadedFloats = LinkedHashMap<Int, Float>()
  private val lastLoadedInts = LinkedHashMap<Int, Int>()
  private val lastLoadedTexts = LinkedHashMap<Int, String>()
  private val lastLoadedData = LinkedHashMap<Int, Any>()
  private val activeFloatOverrides = LinkedHashSet<Int>()
  private val activeIntOverrides = LinkedHashSet<Int>()
  private val activeDataOverrides = LinkedHashSet<Int>()
  private val activeLongOverrides = LinkedHashSet<Int>()
  private val hostActionsLog = ArrayList<RecordedHostAction>()
  private val namedActionsLog = ArrayList<RecordedNamedAction>()
  private val hapticEffectsLog = ArrayList<Int>()
  private val clickAreasLog = ArrayList<RecordedClickArea>()
  private val loadedBitmaps = LinkedHashMap<Int, RecordedBitmap>()

  init {
    mRemoteComposeState.setContext(this)
  }

  /** Immutable snapshot of named variables registered via [loadVariableName]. */
  val namedVariables: Map<String, NamedVariableEntry>
    get() = LinkedHashMap(namedVariablesByName)

  /** Looks up the registered variable name for [id], or `null` if unnamed. */
  fun variableNameForId(id: Int): String? = variableNamesById[id]

  /** Immutable snapshot of host actions recorded via [runAction]. */
  val recordedActions: List<RecordedHostAction>
    get() = hostActionsLog.toList()

  /** Immutable snapshot of named actions recorded via [runNamedAction]. */
  val recordedNamedActions: List<RecordedNamedAction>
    get() = namedActionsLog.toList()

  /** Immutable snapshot of haptic effect types recorded via [hapticEffect]. */
  val recordedHapticEffects: List<Int>
    get() = hapticEffectsLog.toList()

  /** Immutable snapshot of click areas recorded via [addClickArea]. */
  val recordedClickAreas: List<RecordedClickArea>
    get() = clickAreasLog.toList()

  /** Immutable snapshot of bitmaps recorded via [loadBitmap]. */
  val recordedBitmaps: Map<Int, RecordedBitmap>
    get() = LinkedHashMap(loadedBitmaps)

  /** Clears recorded host actions, named actions, and haptic effects. */
  fun clearRecordedEvents() {
    hostActionsLog.clear()
    namedActionsLog.clear()
    hapticEffectsLog.clear()
  }

  /** Clears queued named overrides that have not yet been bound via [loadVariableName]. */
  fun clearPendingOverrides() {
    pendingOverrides.clear()
  }

  override fun header(
    majorVersion: Int,
    minorVersion: Int,
    patchVersion: Int,
    width: Int,
    height: Int,
    capabilities: Long,
    properties: IntMap<Any>?,
  ) {
    super.header(majorVersion, minorVersion, patchVersion, width, height, capabilities, properties)
    numericVarKinds[ID_WINDOW_WIDTH] = NumericKind.FLOAT
    numericVarKinds[ID_WINDOW_HEIGHT] = NumericKind.FLOAT
  }

  override fun loadPathData(instanceId: Int, winding: Int, floatPath: FloatArray) {
    if (instanceId < 0) return
    mRemoteComposeState.putPathData(instanceId, floatPath)
    mRemoteComposeState.putPathWinding(instanceId, winding)
  }

  override fun getPathData(instanceId: Int): FloatArray? =
    mRemoteComposeState.getPathData(instanceId)

  override fun loadVariableName(varName: String, varId: Int, varType: Int) {
    if (varId < 0) return
    namedVariablesByName[varName]?.let { previous ->
      if (variableNamesById[previous.id] == varName) variableNamesById.remove(previous.id)
    }
    entryOwnerById[varId]?.let { previousOwner ->
      if (previousOwner != varName) evictIdFromOwner(previousOwner, varId)
    }
    val entry = NamedVariableEntry(varName, varId, varType)
    namedVariablesByName[varName] = entry
    variableNamesById[varId] = varName
    entryOwnerById[varId] = varName
    val entries = namedVariableEntriesByName.getOrPut(varName) { ArrayList() }
    val existingIndex = entries.indexOfFirst { it.id == varId }
    if (existingIndex >= 0) entries[existingIndex] = entry else entries.add(entry)
    val matchingPending =
      pendingOverrides[varName]?.values?.lastOrNull { matchesType(varType, it) } ?: return
    applyOverride(varId, matchingPending)
  }

  override fun loadColor(id: Int, color: Int) {
    if (id < 0) return
    colorIds.add(id)
    mRemoteComposeState.updateColor(id, color)
  }

  override fun setNamedColorOverride(colorName: String, color: Int) =
    applyOrQueue(colorName, PendingOverride.ColorValue(color))

  override fun setNamedStringOverride(stringName: String, value: String) =
    applyOrQueue(stringName, PendingOverride.StringValue(value))

  override fun clearNamedStringOverride(stringName: String) =
    clearNamedOverride(stringName, ClearKind.STRING) { id ->
      activeDataOverrides.remove(id)
      mRemoteComposeState.clearDataOverride(id)
      lastLoadedTexts[id]?.let { mRemoteComposeState.updateData(id, it) }
    }

  override fun setNamedBooleanOverride(booleanName: String, value: Boolean) =
    applyOrQueue(booleanName, PendingOverride.IntValue(if (value) 1 else 0))

  override fun clearNamedBooleanOverride(booleanName: String) =
    clearNamedIntegerOverride(booleanName)

  override fun setNamedIntegerOverride(integerName: String, value: Int) =
    applyOrQueue(integerName, PendingOverride.IntValue(value))

  override fun clearNamedIntegerOverride(integerName: String) =
    clearNamedOverride(integerName, ClearKind.INTEGER) { id ->
      activeIntOverrides.remove(id)
      mRemoteComposeState.clearIntegerOverride(id)
      lastLoadedInts[id]?.let { mRemoteComposeState.updateInteger(id, it) }
    }

  override fun setNamedFloatOverride(floatName: String, value: Float) =
    applyOrQueue(floatName, PendingOverride.FloatValue(value))

  override fun clearNamedFloatOverride(floatName: String) =
    clearNamedOverride(floatName, ClearKind.FLOAT) { id ->
      activeFloatOverrides.remove(id)
      mRemoteComposeState.clearFloatOverride(id)
      lastLoadedFloats[id]?.let { mRemoteComposeState.updateFloat(id, it) }
    }

  override fun setNamedLong(name: String, value: Long) =
    applyOrQueue(name, PendingOverride.LongValue(value))

  override fun setNamedDataOverride(dataName: String, value: Any) =
    applyOrQueue(dataName, PendingOverride.DataValue(value))

  override fun clearNamedDataOverride(dataName: String) =
    clearNamedOverride(dataName, ClearKind.DATA) { id ->
      activeDataOverrides.remove(id)
      mRemoteComposeState.clearDataOverride(id)
      (lastLoadedData[id] ?: lastLoadedTexts[id])?.let { mRemoteComposeState.updateData(id, it) }
    }

  override fun addCollection(id: Int, collection: ArrayAccess) {
    if (id < 0) return
    mRemoteComposeState.addCollection(id, collection)
  }

  override fun putDataMap(id: Int, map: DataMap) {
    if (id < 0) return
    mRemoteComposeState.putDataMap(id, map)
  }

  override fun getDataMap(id: Int): DataMap? = mRemoteComposeState.getDataMap(id)

  override fun runAction(id: Int, metadata: String) {
    val action = RecordedHostAction(id, metadata)
    hostActionsLog.add(action)
    onHostAction(action)
  }

  override fun runNamedAction(id: Int, value: Any?) {
    val name = getText(id)
    val action = RecordedNamedAction(id, name, value)
    namedActionsLog.add(action)
    onNamedAction(action)
    val doc = currentDocumentOrNull()
    if (doc != null && name != null) doc.runNamedAction(name, value)
  }

  override fun putObject(id: Int, value: Any) {
    if (id < 0) return
    if (value is LongConstant) {
      numericVarKinds[id] = NumericKind.LONG
      if (id in activeLongOverrides) return
    } else {
      dataIds.add(id)
    }
    mRemoteComposeState.updateObject(id, value)
  }

  override fun getObject(id: Int): Any? = mRemoteComposeState.getObject(id)

  override fun hapticEffect(type: Int) {
    hapticEffectsLog.add(type)
    onHaptic(type)
  }

  override fun loadBitmap(
    imageId: Int,
    encoding: Short,
    type: Short,
    width: Int,
    height: Int,
    bitmap: ByteArray,
  ) {
    if (imageId < 0) return
    val record = RecordedBitmap(imageId, encoding, type, width, height, bitmap.size)
    loadedBitmaps[imageId] = record
    lastLoadedData[imageId] = record
    if (imageId in activeDataOverrides) return
    mRemoteComposeState.cacheData(imageId, record)
  }

  override fun loadText(id: Int, text: String) {
    if (id < 0) return
    lastLoadedTexts[id] = text
    textIds.add(id)
    if (id in activeDataOverrides) return
    if (id < OVERRIDE_TABLE_LIMIT) {
      mRemoteComposeState.updateData(id, text)
    } else {
      val previous = mRemoteComposeState.getFromId(id)
      mRemoteComposeState.cacheData(id, text)
      if (previous != text) markVariableDirty(id)
    }
  }

  override fun getText(id: Int): String? = mRemoteComposeState.getFromId(id) as? String

  override fun loadFloat(id: Int, value: Float) {
    if (id < 0) return
    lastLoadedFloats[id] = value
    numericVarKinds[id] = NumericKind.FLOAT
    if (id in activeFloatOverrides) return
    if (id < OVERRIDE_TABLE_LIMIT) {
      mRemoteComposeState.updateFloat(id, value)
    } else {
      val previous = mRemoteComposeState.getFloat(id)
      mRemoteComposeState.cacheFloat(id, value)
      if (previous != value) markVariableDirty(id)
    }
  }

  override fun overrideFloat(id: Int, value: Float) {
    if (id !in 0 until OVERRIDE_TABLE_LIMIT) return
    activeFloatOverrides.add(id)
    numericVarKinds[id] = NumericKind.FLOAT
    mRemoteComposeState.overrideFloat(id, value)
  }

  override fun loadInteger(id: Int, value: Int) {
    if (id !in 0 until OVERRIDE_TABLE_LIMIT) return
    lastLoadedInts[id] = value
    numericVarKinds[id] = NumericKind.INT
    if (id in activeIntOverrides) return
    mRemoteComposeState.updateInteger(id, value)
  }

  override fun overrideInteger(id: Int, value: Int) {
    if (id !in 0 until OVERRIDE_TABLE_LIMIT) return
    activeIntOverrides.add(id)
    numericVarKinds[id] = NumericKind.INT
    mRemoteComposeState.overrideInteger(id, value)
  }

  override fun overrideText(id: Int, valueId: Int) {
    if (id !in 0 until OVERRIDE_TABLE_LIMIT) return
    val replacement = getText(valueId) ?: return
    activeDataOverrides.add(id)
    textIds.add(id)
    mRemoteComposeState.overrideData(id, replacement)
  }

  override fun loadAnimatedFloat(id: Int, animatedFloat: FloatExpression) =
    loadCachedData(id, animatedFloat)

  override fun loadShader(id: Int, value: ShaderData) = loadCachedData(id, value)

  override fun getFloat(id: Int): Float = mRemoteComposeState.getFloat(id)

  override fun getInteger(id: Int): Int = mRemoteComposeState.getInteger(id)

  override fun getLong(id: Int): Long {
    val raw = mRemoteComposeState.getObject(id) ?: mRemoteComposeState.getFromId(id)
    return when (raw) {
      is LongConstant -> raw.value
      is Number -> raw.toLong()
      else -> mRemoteComposeState.getInteger(id).toLong()
    }
  }

  override fun getColor(id: Int): Int = mRemoteComposeState.getColor(id)

  override fun listensTo(id: Int, variableSupport: VariableSupport) {
    if (id < 0) return
    mRemoteComposeState.listenToVar(id, variableSupport)
  }

  override fun getListeners(id: Int): ArrayList<VariableSupport>? =
    mRemoteComposeState.getListeners(id)

  override fun markVariableDirty(id: Int) = mRemoteComposeState.markVariableDirty(id)

  override fun updateOps(): Int = mRemoteComposeState.getOpsToUpdate(this, clock.millis())

  override fun getShader(id: Int): ShaderData? = mRemoteComposeState.getFromId(id) as? ShaderData

  override fun addClickArea(
    id: Int,
    contentDescriptionId: Int,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    metadataId: Int,
  ) {
    val description = getText(contentDescriptionId)
    val metadata = getText(metadataId)
    clickAreasLog.add(RecordedClickArea(id, description, left, top, right, bottom, metadata))
    currentDocumentOrNull()?.addClickArea(id, description, left, top, right, bottom, metadata)
  }

  override fun clearVariables() {
    namedVariablesByName.clear()
    namedVariableEntriesByName.clear()
    entryOwnerById.clear()
    variableNamesById.clear()
    numericVarKinds.clear()
    textIds.clear()
    colorIds.clear()
    dataIds.clear()
    lastLoadedFloats.clear()
    lastLoadedInts.clear()
    lastLoadedTexts.clear()
    lastLoadedData.clear()
    activeFloatOverrides.clear()
    activeIntOverrides.clear()
    activeDataOverrides.clear()
    activeLongOverrides.clear()
    clickAreasLog.clear()
    loadedBitmaps.clear()
    mRemoteComposeState = RemoteComposeState().also { it.setContext(this) }
  }

  /**
   * Returns an immutable, ID-sorted snapshot of all tracked variables, texts, colors, and data
   * objects currently held in [mRemoteComposeState].
   */
  fun snapshotState(): Map<Int, Any?> {
    val snapshot = TreeMap<Int, Any?>()
    for (id in dataIds) {
      snapshot[id] = mRemoteComposeState.getObject(id) ?: mRemoteComposeState.getFromId(id)
    }
    for (id in colorIds) snapshot[id] = getColor(id)
    for (id in textIds) getText(id)?.let { snapshot[id] = it }
    for ((id, kind) in numericVarKinds) {
      val value = readNumeric(id, kind)
      snapshot[id] = if (value is Float) StateTraceFormatter.canonicalFloat(value) else value
    }
    return LinkedHashMap(snapshot)
  }

  /** Formats the current tracked variable, text, and color state as a canonical trace line. */
  fun formatStateTrace(frame: Int): String {
    val variables = numericVarKinds.mapValues { (id, kind) -> readNumeric(id, kind) }
    val texts = LinkedHashMap<Int, String>(textIds.size)
    for (id in textIds) getText(id)?.let { texts[id] = it }
    val colors = colorIds.associateWith(::getColor)
    return StateTraceFormatter.formatStateTrace(frame, variables, texts, colors)
  }

  private fun readNumeric(id: Int, kind: NumericKind): Number =
    when (kind) {
      NumericKind.FLOAT -> getFloat(id)
      NumericKind.INT -> getInteger(id)
      NumericKind.LONG -> getLong(id)
    }

  private fun loadCachedData(id: Int, value: Any) {
    if (id < 0) return
    lastLoadedData[id] = value
    dataIds.add(id)
    if (id in activeDataOverrides) return
    mRemoteComposeState.cacheData(id, value)
  }

  private fun evictIdFromOwner(ownerName: String, varId: Int) {
    val ownerEntries = namedVariableEntriesByName[ownerName]
    if (ownerEntries != null) {
      ownerEntries.removeAll { it.id == varId }
      if (ownerEntries.isEmpty()) namedVariableEntriesByName.remove(ownerName)
    }
    if (namedVariablesByName[ownerName]?.id == varId) {
      val remaining = namedVariableEntriesByName[ownerName]?.lastOrNull()
      if (remaining != null) {
        namedVariablesByName[ownerName] = remaining
        variableNamesById[remaining.id] = ownerName
      } else {
        namedVariablesByName.remove(ownerName)
      }
    }
  }

  private fun applyOrQueue(name: String, override: PendingOverride) {
    val slots = pendingOverrides.getOrPut(name) { LinkedHashMap() }
    val slot = slotFor(override)
    slots.remove(slot)
    slots[slot] = override
    val entries = namedVariableEntriesByName[name] ?: return
    for (entry in entries) {
      if (matchesType(entry.type, override)) applyOverride(entry.id, override)
    }
  }

  private fun clearNamedOverride(name: String, kind: ClearKind, clearState: (Int) -> Unit) {
    val slots = pendingOverrides[name]
    if (slots != null) {
      slots.entries.removeAll { matchesClearKind(it.value, kind) }
      if (slots.isEmpty()) pendingOverrides.remove(name)
    }
    val entries = namedVariableEntriesByName[name] ?: return
    for (entry in entries) {
      if (!matchesClearVarType(entry.type, kind)) continue
      val surviving = pendingOverrides[name]?.values?.lastOrNull { matchesType(entry.type, it) }
      if (surviving != null) applyOverride(entry.id, surviving) else clearState(entry.id)
    }
  }

  private fun slotFor(override: PendingOverride): OverrideSlot =
    when (override) {
      is PendingOverride.StringValue -> OverrideSlot.STRING
      is PendingOverride.FloatValue -> OverrideSlot.FLOAT
      is PendingOverride.IntValue -> OverrideSlot.INT_OR_BOOL
      is PendingOverride.ColorValue -> OverrideSlot.COLOR
      is PendingOverride.LongValue -> OverrideSlot.LONG
      is PendingOverride.DataValue -> OverrideSlot.DATA
    }

  private fun matchesType(varType: Int, override: PendingOverride): Boolean =
    when (override) {
      is PendingOverride.StringValue -> varType == NamedVariable.STRING_TYPE
      is PendingOverride.FloatValue -> varType == NamedVariable.FLOAT_TYPE
      is PendingOverride.IntValue -> varType == NamedVariable.INT_TYPE
      is PendingOverride.ColorValue -> varType == NamedVariable.COLOR_TYPE
      is PendingOverride.LongValue -> varType == NamedVariable.LONG_TYPE
      is PendingOverride.DataValue -> !isPrimitiveVarType(varType)
    }

  private fun matchesClearKind(override: PendingOverride, kind: ClearKind): Boolean =
    when (kind) {
      ClearKind.STRING -> override is PendingOverride.StringValue
      ClearKind.FLOAT -> override is PendingOverride.FloatValue
      ClearKind.INTEGER -> override is PendingOverride.IntValue
      ClearKind.DATA ->
        override is PendingOverride.DataValue || override is PendingOverride.StringValue
    }

  private fun matchesClearVarType(varType: Int, kind: ClearKind): Boolean =
    when (kind) {
      ClearKind.STRING -> varType == NamedVariable.STRING_TYPE
      ClearKind.FLOAT -> varType == NamedVariable.FLOAT_TYPE
      ClearKind.INTEGER -> varType == NamedVariable.INT_TYPE
      ClearKind.DATA -> !isPrimitiveVarType(varType)
    }

  private fun isPrimitiveVarType(varType: Int): Boolean =
    varType == NamedVariable.FLOAT_TYPE ||
      varType == NamedVariable.INT_TYPE ||
      varType == NamedVariable.COLOR_TYPE ||
      varType == NamedVariable.LONG_TYPE

  private fun applyOverride(id: Int, override: PendingOverride) {
    if (id < 0) return
    when (override) {
      is PendingOverride.ColorValue -> {
        colorIds.add(id)
        mRemoteComposeState.overrideColor(id, override.color)
      }
      is PendingOverride.LongValue -> {
        activeLongOverrides.add(id)
        numericVarKinds[id] = NumericKind.LONG
        mRemoteComposeState.updateObject(id, LongConstant(id, override.value))
        markVariableDirty(id)
      }
      is PendingOverride.IntValue -> overrideInteger(id, override.value)
      is PendingOverride.FloatValue -> overrideFloat(id, override.value)
      is PendingOverride.StringValue -> applyDataOverride(id, override.value, isText = true)
      is PendingOverride.DataValue -> applyDataOverride(id, override.value, isText = false)
    }
  }

  private fun applyDataOverride(id: Int, value: Any, isText: Boolean) {
    if (id >= OVERRIDE_TABLE_LIMIT) return
    activeDataOverrides.add(id)
    if (isText) textIds.add(id) else dataIds.add(id)
    mRemoteComposeState.overrideData(id, value)
  }

  private fun currentDocumentOrNull(): CoreDocument? = mDocument

  private companion object {
    const val OVERRIDE_TABLE_LIMIT = 10_000
  }
}
