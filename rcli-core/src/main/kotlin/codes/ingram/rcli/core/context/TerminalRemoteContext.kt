package codes.ingram.rcli.core.context

import androidx.compose.remote.core.RemoteClock
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.TouchListener
import androidx.compose.remote.core.VariableSupport
import androidx.compose.remote.core.operations.BitmapData
import androidx.compose.remote.core.operations.FloatExpression
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.operations.ShaderData
import androidx.compose.remote.core.operations.utilities.ArrayAccess
import androidx.compose.remote.core.operations.utilities.DataMap
import androidx.compose.remote.core.types.LongConstant
import codes.ingram.rcli.core.context.NamedVariableStore.ClearKind
import codes.ingram.rcli.core.context.NamedVariableStore.OverrideValue
import codes.ingram.rcli.core.events.HostActionEvent

/**
 * Pure-JVM [RemoteContext] implementation backing terminal RemoteCompose document playback.
 *
 * Delegates all state storage, variable listeners, overrides, collections, paths, shaders, and
 * timing queries faithfully to [mRemoteComposeState], while exposing decoded bitmaps ([getBitmap]),
 * embedded font payloads ([getFontData]), host action/haptic callbacks, and deterministic live
 * state snapshots ([snapshotState]) for conformance tracing.
 *
 * Override semantics honor upstream `RemoteComposeState`'s `[0, 10_000)` override array bounds
 * without throwing on out-of-range IDs. Named variable overrides may be registered either before or
 * after `loadVariableName`; [clearVariables] clears document-scoped registrations and caches while
 * preserving host-configured pending overrides across `CoreDocument.initializeContext(context)`.
 */
@Suppress("TooManyFunctions") // Direct subclass of upstream 42-abstract-method RemoteContext
public class TerminalRemoteContext(
  clock: RemoteClock = RemoteClock.SYSTEM,
  private val bitmapLoader: BitmapLoader = DefaultBitmapLoader,
  private val onHostAction: (HostActionEvent) -> Unit = {},
  private val onHaptic: (Int) -> Unit = {},
  private val systemColorPalette: SystemColorPalette = SystemColorPalette.NONE,
) : NullSafeRemoteContextAdapter(clock) {

  private enum class StateKind {
    FLOAT,
    INTEGER,
    COLOR,
    TEXT,
    LONG,
    DATA,
    SHADER,
    PATH,
    DATA_MAP,
    COLLECTION,
    OBJECT,
    FONT,
  }

  private data class BaselineData(val value: Any, val kind: StateKind)

  private val namedVariables = NamedVariableStore()
  private val fonts: MutableMap<Int, ByteArray> = HashMap()
  private val trackedKinds: MutableMap<Int, StateKind> = HashMap()
  private val lockedFloatOverrides: MutableSet<Int> = HashSet()
  private val lockedIntOverrides: MutableSet<Int> = HashSet()
  private val lockedDataOverrides: MutableSet<Int> = HashSet()
  private val overriddenLongs: MutableMap<Int, Long> = HashMap()
  private val baselineFloats: MutableMap<Int, Float> = HashMap()
  private val baselineInts: MutableMap<Int, Int> = HashMap()
  private val baselineColors: MutableMap<Int, Int> = HashMap()
  private val defaultColorIds: MutableMap<Int, Int> = HashMap()
  private val baselineLongs: MutableMap<Int, Long> = HashMap()
  private val baselineData: MutableMap<Int, BaselineData> = HashMap()

  init {
    mRemoteComposeState.setContext(this)
  }

  /** Returns the decoded bitmap registered for [id], or `null` if unavailable. */
  public fun getBitmap(id: Int): DecodedBitmap? =
    mRemoteComposeState.getFromId(id) as? DecodedBitmap

  /** Returns a defensive copy of the raw font bytes registered for [id], or `null` if absent. */
  public fun getFontData(id: Int): ByteArray? {
    ensureStateContext()
    return fonts[id]?.copyOf()
  }

  /**
   * Returns a deterministic snapshot of all tracked state IDs sorted in ascending ID order,
   * reflecting live values (including active overrides and clears) from [mRemoteComposeState].
   */
  public fun snapshotState(): Map<Int, Any?> {
    ensureStateContext()
    val snapshot = LinkedHashMap<Int, Any?>(trackedKinds.size)
    for (id in trackedKinds.keys.sorted()) {
      val kind = trackedKinds[id] ?: continue
      snapshot[id] = readStateValue(id, kind)
    }
    return snapshot
  }

  protected override fun onLoadPathData(instanceId: Int, winding: Int, floatPath: FloatArray?) {
    if (floatPath == null || isInvalidMapKey(instanceId)) return
    ensureStateContext()
    mRemoteComposeState.putPathData(instanceId, floatPath)
    mRemoteComposeState.putPathWinding(instanceId, winding)
    trackedKinds[instanceId] = StateKind.PATH
  }

  override fun getPathData(instanceId: Int): FloatArray? =
    mRemoteComposeState.getPathData(instanceId)

  protected override fun onLoadVariableName(varName: String?, varId: Int, varType: Int) {
    if (varName == null) return
    namedVariables.registerVariable(varName, varId, varType, ::applyNamedOverride)
    if (varType == NamedVariable.COLOR_TYPE && !isInvalidMapKey(varId)) {
      val paletteArgb = systemColorPalette.resolveNamedColor(varName) ?: return
      ensureStateContext()
      defaultColorIds[varId] = paletteArgb
      if (!namedVariables.hasPendingColorOverride(varName)) {
        overrideColorInternal(varId, paletteArgb)
      }
    }
  }

  override fun loadColor(id: Int, color: Int) {
    if (isInvalidMapKey(id)) return
    ensureStateContext()
    baselineColors[id] = color
    mRemoteComposeState.updateColor(id, color)
    trackedKinds[id] = StateKind.COLOR
  }

  override fun getColor(id: Int): Int = mRemoteComposeState.getColor(id)

  protected override fun onSetNamedColorOverride(colorName: String?, color: Int) {
    if (colorName == null) return
    namedVariables.setOverride(colorName, OverrideValue.ColorValue(color), ::applyNamedOverride)
  }

  internal fun clearNamedColorOverride(colorName: String) {
    ensureStateContext()
    val clearedIds = ArrayList<Int>()
    namedVariables.clearOverride(colorName, ClearKind.COLOR, ::applyNamedOverride) { id ->
      clearedIds.add(id)
    }
    if (clearedIds.isNotEmpty()) {
      mRemoteComposeState.clearColorOverride()
      namedVariables.reapplyPendingColorOverrides(::applyNamedOverride)
      val explicitIds = namedVariables.overriddenColorIds()
      for ((id, argb) in defaultColorIds) {
        if (id !in explicitIds) overrideColorInternal(id, argb)
      }
      for (id in clearedIds) {
        if (id in defaultColorIds) continue
        val baseline = baselineColors[id]
        if (baseline != null) {
          mRemoteComposeState.updateColor(id, baseline)
          trackedKinds[id] = StateKind.COLOR
        } else {
          markVariableDirty(id)
        }
      }
    }
  }

  protected override fun onSetNamedStringOverride(stringName: String?, value: String?) {
    if (stringName == null || value == null) return
    namedVariables.setOverride(stringName, OverrideValue.StringValue(value), ::applyNamedOverride)
  }

  protected override fun onClearNamedStringOverride(stringName: String?) {
    if (stringName == null) return
    namedVariables.clearOverride(
      stringName,
      ClearKind.STRING,
      ::applyNamedOverride,
      ::clearDataOverrideInternal,
    )
  }

  protected override fun onSetNamedBooleanOverride(booleanName: String?, value: Boolean) {
    if (booleanName == null) return
    namedVariables.setOverride(booleanName, OverrideValue.BooleanValue(value), ::applyNamedOverride)
  }

  protected override fun onClearNamedBooleanOverride(booleanName: String?) {
    if (booleanName == null) return
    namedVariables.clearOverride(
      booleanName,
      ClearKind.BOOLEAN,
      ::applyNamedOverride,
      ::clearIntegerOverrideInternal,
    )
  }

  protected override fun onSetNamedIntegerOverride(integerName: String?, value: Int) {
    if (integerName == null) return
    namedVariables.setOverride(integerName, OverrideValue.IntValue(value), ::applyNamedOverride)
  }

  protected override fun onClearNamedIntegerOverride(integerName: String?) {
    if (integerName == null) return
    namedVariables.clearOverride(
      integerName,
      ClearKind.INTEGER,
      ::applyNamedOverride,
      ::clearIntegerOverrideInternal,
    )
  }

  protected override fun onSetNamedFloatOverride(floatName: String?, value: Float) {
    if (floatName == null) return
    namedVariables.setOverride(floatName, OverrideValue.FloatValue(value), ::applyNamedOverride)
  }

  protected override fun onClearNamedFloatOverride(floatName: String?) {
    if (floatName == null) return
    namedVariables.clearOverride(
      floatName,
      ClearKind.FLOAT,
      ::applyNamedOverride,
      ::clearFloatOverrideInternal,
    )
  }

  protected override fun onSetNamedLong(name: String?, value: Long) {
    if (name == null) return
    namedVariables.setOverride(name, OverrideValue.LongValue(value), ::applyNamedOverride)
  }

  internal fun clearNamedLongOverride(name: String) {
    namedVariables.clearOverride(
      name,
      ClearKind.LONG,
      ::applyNamedOverride,
      ::clearLongOverrideInternal,
    )
  }

  protected override fun onSetNamedDataOverride(dataName: String?, value: Any?) {
    if (dataName == null || value == null) return
    namedVariables.setOverride(dataName, OverrideValue.DataValue(value), ::applyNamedOverride)
  }

  protected override fun onClearNamedDataOverride(dataName: String?) {
    if (dataName == null) return
    namedVariables.clearOverride(
      dataName,
      ClearKind.DATA,
      ::applyNamedOverride,
      ::clearDataOverrideInternal,
    )
  }

  protected override fun onAddCollection(id: Int, collection: ArrayAccess?) {
    if (collection == null || isInvalidMapKey(id)) return
    ensureStateContext()
    mRemoteComposeState.addCollection(id, collection)
    trackedKinds[id] = StateKind.COLLECTION
  }

  protected override fun onPutDataMap(id: Int, map: DataMap?) {
    if (map == null || isInvalidMapKey(id)) return
    ensureStateContext()
    mRemoteComposeState.putDataMap(id, map)
    trackedKinds[id] = StateKind.DATA_MAP
  }

  override fun getDataMap(id: Int): DataMap? = mRemoteComposeState.getDataMap(id)

  protected override fun onRunAction(id: Int, metadata: String?) {
    onHostAction(HostActionEvent.IdAction(id, metadata ?: ""))
  }

  override fun runNamedAction(id: Int, value: Any?) {
    val name = getText(id) ?: return
    onHostAction(HostActionEvent.NamedAction(name, value))
  }

  protected override fun onPutObject(id: Int, value: Any?) {
    if (isInvalidMapKey(id)) return
    ensureStateContext()
    if (value is LongConstant) {
      baselineLongs[id] = value.value
      val overridden = overriddenLongs[id]
      val stored = if (overridden != null) LongConstant(id, overridden) else value
      updateStateObject(id, stored)
      trackedKinds[id] = StateKind.LONG
      return
    }
    updateStateObject(id, value)
    if (value !is FontInfo && (value !is BitmapData || id !in lockedDataOverrides)) {
      trackedKinds[id] = StateKind.OBJECT
    }
  }

  override fun getObject(id: Int): Any? = mRemoteComposeState.getObject(id)

  override fun hapticEffect(type: Int) {
    onHaptic(type)
  }

  protected override fun onLoadBitmap(
    imageId: Int,
    encoding: Short,
    type: Short,
    width: Int,
    height: Int,
    bitmap: ByteArray?,
  ) {
    if (bitmap == null || isInvalidMapKey(imageId)) return
    ensureStateContext()
    val decoded = bitmapLoader.decode(encoding, type, width, height, bitmap) ?: return
    if (isWithinOverrideBounds(imageId)) {
      baselineData[imageId] = BaselineData(decoded, StateKind.DATA)
    }
    if (imageId in lockedDataOverrides) return
    if (!mRemoteComposeState.containsId(imageId) || !isWithinOverrideBounds(imageId)) {
      mRemoteComposeState.cacheData(imageId, decoded)
    } else {
      mRemoteComposeState.updateData(imageId, decoded)
    }
    if (mRemoteComposeState.getFromId(imageId) === decoded) {
      trackedKinds[imageId] = StateKind.DATA
    }
  }

  protected override fun onLoadFont(id: Int, data: ByteArray?) {
    if (data == null || isInvalidMapKey(id)) return
    ensureStateContext()
    val copy = data.copyOf()
    fonts[id] = copy
    val existing = mRemoteComposeState.getObject(id)
    if (existing == null || existing is FontInfo) {
      superLoadFont(id, copy.copyOf())
    }
    trackedKinds[id] = StateKind.FONT
  }

  protected override fun onLoadText(id: Int, text: String?) {
    if (text == null || isInvalidMapKey(id)) return
    ensureStateContext()
    if (isWithinOverrideBounds(id)) {
      baselineData[id] = BaselineData(text, StateKind.TEXT)
    }
    if (id in lockedDataOverrides) return
    if (!mRemoteComposeState.containsId(id) || !isWithinOverrideBounds(id)) {
      mRemoteComposeState.cacheData(id, text)
    } else {
      mRemoteComposeState.updateData(id, text)
    }
    if (mRemoteComposeState.getFromId(id) === text) {
      trackedKinds[id] = StateKind.TEXT
    }
  }

  override fun getText(id: Int): String? = mRemoteComposeState.getFromId(id) as? String

  override fun loadFloat(id: Int, value: Float) {
    if (!isWithinOverrideBounds(id)) return
    ensureStateContext()
    baselineFloats[id] = value
    if (id in lockedFloatOverrides) return
    mRemoteComposeState.updateFloat(id, value)
    trackedKinds[id] = StateKind.FLOAT
  }

  override fun overrideFloat(id: Int, value: Float) {
    if (!isWithinOverrideBounds(id)) return
    ensureStateContext()
    if (!mRemoteComposeState.isFloatOverridden(id) && mRemoteComposeState.getFloat(id) == value) {
      mRemoteComposeState.cacheFloat(id, if (value == 0f) 1f else 0f)
    }
    mRemoteComposeState.overrideFloat(id, value)
    lockedFloatOverrides.add(id)
    trackedKinds[id] = StateKind.FLOAT
  }

  override fun loadInteger(id: Int, value: Int) {
    if (!isWithinOverrideBounds(id)) return
    ensureStateContext()
    baselineInts[id] = value
    if (id in lockedIntOverrides) return
    mRemoteComposeState.updateInteger(id, value)
    trackedKinds[id] = StateKind.INTEGER
  }

  override fun overrideInteger(id: Int, value: Int) {
    if (!isWithinOverrideBounds(id)) return
    ensureStateContext()
    if (id !in lockedIntOverrides && mRemoteComposeState.getInteger(id) == value) {
      primeIntegerOverrideSilently(id, value)
    }
    mRemoteComposeState.overrideInteger(id, value)
    lockedIntOverrides.add(id)
    trackedKinds[id] = StateKind.INTEGER
  }

  override fun overrideText(id: Int, valueId: Int) {
    val text = getText(valueId) ?: return
    overrideDataValue(id, text, StateKind.TEXT)
  }

  protected override fun onLoadAnimatedFloat(id: Int, animatedFloat: FloatExpression?) {
    if (animatedFloat == null || isInvalidMapKey(id)) return
    ensureStateContext()
    mRemoteComposeState.cacheData(id, animatedFloat)
    trackedKinds[id] = StateKind.DATA
  }

  protected override fun onLoadShader(id: Int, value: ShaderData?) {
    if (value == null || isInvalidMapKey(id)) return
    ensureStateContext()
    mRemoteComposeState.cacheData(id, value)
    trackedKinds[id] = StateKind.SHADER
  }

  override fun getShader(id: Int): ShaderData? = mRemoteComposeState.getFromId(id) as? ShaderData

  override fun getFloat(id: Int): Float = mRemoteComposeState.getFloat(id)

  override fun getInteger(id: Int): Int = mRemoteComposeState.getInteger(id)

  override fun getLong(id: Int): Long =
    when (val obj = mRemoteComposeState.getObject(id) ?: mRemoteComposeState.getFromId(id)) {
      is LongConstant -> obj.value
      is Long -> obj
      else -> 0L
    }

  protected override fun onListensTo(id: Int, variableSupport: VariableSupport?) {
    if (variableSupport == null || isInvalidMapKey(id)) return
    mRemoteComposeState.listenToVar(id, variableSupport)
  }

  override fun getListeners(id: Int): ArrayList<VariableSupport>? =
    mRemoteComposeState.getListeners(id)

  override fun markVariableDirty(id: Int) {
    ensureStateContext()
    mRemoteComposeState.markVariableDirty(id)
  }

  override fun updateOps(): Int = mRemoteComposeState.getOpsToUpdate(this, currentTime)

  protected override fun onAddTouchListener(touchListener: TouchListener?) {
    if (touchListener == null) return
    document?.addTouchListener(touchListener)
  }

  override fun addClickArea(
    id: Int,
    contentDescriptionId: Int,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    metadataId: Int,
  ) {
    val activeDocument = document ?: return
    activeDocument.addClickArea(
      id,
      getText(contentDescriptionId),
      left,
      top,
      right,
      bottom,
      getText(metadataId),
    )
  }

  /**
   * Clears document-scoped variable registrations, fonts, tracked state IDs, and active ID override
   * locks. Host-configured pending named overrides are preserved so overrides configured before
   * `CoreDocument.initializeContext(context)` take effect when `loadVariableName` executes.
   */
  override fun clearVariables() {
    for (id in lockedFloatOverrides) {
      mRemoteComposeState.clearFloatOverride(id)
    }
    for (id in lockedIntOverrides) {
      mRemoteComposeState.clearIntegerOverride(id)
    }
    for (id in lockedDataOverrides) {
      mRemoteComposeState.clearDataOverride(id)
    }
    mRemoteComposeState.clearColorOverride()
    namedVariables.clearRegistrations()
    fonts.clear()
    trackedKinds.clear()
    lockedFloatOverrides.clear()
    lockedIntOverrides.clear()
    lockedDataOverrides.clear()
    overriddenLongs.clear()
    baselineFloats.clear()
    baselineInts.clear()
    baselineColors.clear()
    defaultColorIds.clear()
    baselineLongs.clear()
    baselineData.clear()
  }

  private fun applyNamedOverride(id: Int, override: OverrideValue) {
    when (override) {
      is OverrideValue.StringValue -> overrideDataValue(id, override.value, StateKind.TEXT)
      is OverrideValue.FloatValue -> overrideFloat(id, override.value)
      is OverrideValue.IntValue -> overrideInteger(id, override.value)
      is OverrideValue.BooleanValue -> overrideInteger(id, if (override.value) 1 else 0)
      is OverrideValue.ColorValue -> overrideColorInternal(id, override.value)
      is OverrideValue.LongValue -> overrideLongInternal(id, override.value)
      is OverrideValue.DataValue -> overrideDataValue(id, override.value, StateKind.DATA)
    }
  }

  private fun overrideColorInternal(id: Int, color: Int) {
    if (isInvalidMapKey(id)) return
    ensureStateContext()
    mRemoteComposeState.overrideColor(id, color)
    trackedKinds[id] = StateKind.COLOR
  }

  private fun overrideDataValue(id: Int, value: Any, kind: StateKind) {
    if (!isWithinOverrideBounds(id)) return
    ensureStateContext()
    if (id !in lockedDataOverrides && mRemoteComposeState.getFromId(id) === value) {
      mRemoteComposeState.cacheData(id, DATA_OVERRIDE_SENTINEL)
    }
    mRemoteComposeState.overrideData(id, value)
    lockedDataOverrides.add(id)
    trackedKinds[id] = kind
  }

  private fun overrideLongInternal(id: Int, value: Long) {
    if (isInvalidMapKey(id)) return
    ensureStateContext()
    overriddenLongs[id] = value
    updateStateObject(id, LongConstant(id, value))
    markVariableDirty(id)
    trackedKinds[id] = StateKind.LONG
  }

  private fun clearDataOverrideInternal(id: Int) {
    if (!isWithinOverrideBounds(id)) return
    ensureStateContext()
    lockedDataOverrides.remove(id)
    mRemoteComposeState.clearDataOverride(id)
    val baseline = baselineData[id]
    if (baseline != null) {
      mRemoteComposeState.updateData(id, baseline.value)
      trackedKinds[id] = baseline.kind
    }
  }

  private fun clearIntegerOverrideInternal(id: Int) {
    if (!isWithinOverrideBounds(id)) return
    ensureStateContext()
    lockedIntOverrides.remove(id)
    mRemoteComposeState.clearIntegerOverride(id)
    val baseline = baselineInts[id]
    if (baseline != null) {
      mRemoteComposeState.updateInteger(id, baseline)
      trackedKinds[id] = StateKind.INTEGER
    }
  }

  private fun clearFloatOverrideInternal(id: Int) {
    if (!isWithinOverrideBounds(id)) return
    ensureStateContext()
    lockedFloatOverrides.remove(id)
    mRemoteComposeState.clearFloatOverride(id)
    val baseline = baselineFloats[id]
    if (baseline != null) {
      mRemoteComposeState.updateFloat(id, baseline)
      if (mRemoteComposeState.getFloat(id).toRawBits() != baseline.toRawBits()) {
        mRemoteComposeState.cacheFloat(id, baseline)
      }
      trackedKinds[id] = StateKind.FLOAT
    }
  }

  private fun clearLongOverrideInternal(id: Int) {
    if (isInvalidMapKey(id)) return
    ensureStateContext()
    overriddenLongs.remove(id)
    val baseline = baselineLongs[id]
    if (baseline != null) {
      updateStateObject(id, LongConstant(id, baseline))
      trackedKinds[id] = StateKind.LONG
    }
    markVariableDirty(id)
  }

  private fun primeIntegerOverrideSilently(id: Int, value: Int) {
    val dummy = if (value == 0) 1 else 0
    val listeners = mRemoteComposeState.getListeners(id)
    if (listeners.isNullOrEmpty()) {
      mRemoteComposeState.overrideInteger(id, dummy)
      return
    }
    val saved = ArrayList(listeners)
    listeners.clear()
    try {
      mRemoteComposeState.overrideInteger(id, dummy)
    } finally {
      listeners.addAll(saved)
    }
  }

  private fun readStateValue(id: Int, kind: StateKind): Any? =
    when (kind) {
      StateKind.FLOAT -> getFloat(id)
      StateKind.INTEGER -> getInteger(id)
      StateKind.COLOR -> getColor(id)
      StateKind.TEXT -> getText(id)
      StateKind.LONG -> getLong(id)
      StateKind.DATA -> mRemoteComposeState.getFromId(id)
      StateKind.SHADER -> getShader(id)
      StateKind.PATH -> getPathData(id)?.copyOf()
      StateKind.DATA_MAP -> getDataMap(id)
      StateKind.COLLECTION -> mRemoteComposeState.getArray(id)
      StateKind.OBJECT -> getObject(id)
      StateKind.FONT -> getFontData(id)
    }

  private fun ensureStateContext() {
    if (mRemoteComposeState.remoteContext == null) {
      lockedFloatOverrides.clear()
      lockedIntOverrides.clear()
      lockedDataOverrides.clear()
      overriddenLongs.clear()
      baselineFloats.clear()
      baselineInts.clear()
      baselineColors.clear()
      defaultColorIds.clear()
      baselineLongs.clear()
      baselineData.clear()
      fonts.clear()
      trackedKinds.clear()
      mRemoteComposeState.setContext(this)
    }
  }

  private fun isInvalidMapKey(id: Int): Boolean = id == Int.MIN_VALUE

  private fun isWithinOverrideBounds(id: Int): Boolean = id in 0 until OVERRIDE_ARRAY_LIMIT

  private companion object {
    /** Fixed length of `RemoteComposeState`'s internal `m*Override` boolean arrays. */
    private const val OVERRIDE_ARRAY_LIMIT: Int = 10_000

    /** Unique sentinel used to prime `RemoteComposeState.overrideData` on same-reference locks. */
    private val DATA_OVERRIDE_SENTINEL: Any = Any()
  }
}
