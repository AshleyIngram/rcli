package codes.ingram.rcli.core.context

import androidx.compose.remote.core.RemoteClock
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.TouchListener
import androidx.compose.remote.core.VariableSupport
import androidx.compose.remote.core.operations.FloatExpression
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
) : NullSafeRemoteContextAdapter(clock) {

  private enum class StateKind {
    FLOAT,
    INTEGER,
    COLOR,
    TEXT,
    LONG,
    DATA,
    BITMAP,
    SHADER,
    PATH,
    DATA_MAP,
    COLLECTION,
    OBJECT,
    FONT,
  }

  private val namedVariables = NamedVariableStore()
  private val bitmaps: MutableMap<Int, DecodedBitmap> = HashMap()
  private val fonts: MutableMap<Int, ByteArray> = HashMap()
  private val trackedKinds: MutableMap<Int, StateKind> = HashMap()
  private val lockedFloatOverrides: MutableSet<Int> = HashSet()
  private val lockedIntOverrides: MutableSet<Int> = HashSet()
  private val lockedDataOverrides: MutableSet<Int> = HashSet()
  private val overriddenLongs: MutableMap<Int, Long> = HashMap()

  init {
    mRemoteComposeState.setContext(this)
  }

  /** Returns the decoded bitmap registered for [id], or `null` if unavailable. */
  public fun getBitmap(id: Int): DecodedBitmap? =
    if (id in lockedDataOverrides) {
      mRemoteComposeState.getFromId(id) as? DecodedBitmap
    } else {
      (mRemoteComposeState.getFromId(id) as? DecodedBitmap) ?: bitmaps[id]
    }

  /** Returns a defensive copy of the raw font bytes registered for [id], or `null` if absent. */
  public fun getFontData(id: Int): ByteArray? = fonts[id]?.copyOf()

  /**
   * Returns a deterministic snapshot of all tracked state IDs sorted in ascending ID order,
   * reflecting live values (including active overrides and clears) from [mRemoteComposeState].
   */
  public fun snapshotState(): Map<Int, Any?> {
    val snapshot = LinkedHashMap<Int, Any?>(trackedKinds.size)
    for (id in trackedKinds.keys.sorted()) {
      val kind = trackedKinds[id] ?: continue
      snapshot[id] = readStateValue(id, kind)
    }
    return snapshot
  }

  override fun onLoadPathData(instanceId: Int, winding: Int, floatPath: FloatArray?) {
    if (floatPath == null || isInvalidMapKey(instanceId)) return
    mRemoteComposeState.putPathData(instanceId, floatPath)
    mRemoteComposeState.putPathWinding(instanceId, winding)
    trackedKinds[instanceId] = StateKind.PATH
  }

  override fun getPathData(instanceId: Int): FloatArray? =
    mRemoteComposeState.getPathData(instanceId)

  override fun loadVariableName(varName: String, varId: Int, varType: Int) {
    namedVariables.registerVariable(varName, varId, varType, ::applyNamedOverride)
  }

  override fun loadColor(id: Int, color: Int) {
    if (isInvalidMapKey(id)) return
    ensureStateContext()
    mRemoteComposeState.updateColor(id, color)
    trackedKinds[id] = StateKind.COLOR
  }

  override fun getColor(id: Int): Int = mRemoteComposeState.getColor(id)

  override fun setNamedColorOverride(colorName: String, color: Int) {
    namedVariables.setOverride(colorName, OverrideValue.ColorValue(color), ::applyNamedOverride)
  }

  override fun setNamedStringOverride(stringName: String, value: String) {
    namedVariables.setOverride(stringName, OverrideValue.StringValue(value), ::applyNamedOverride)
  }

  override fun clearNamedStringOverride(stringName: String) {
    namedVariables.clearOverride(stringName, ClearKind.STRING, ::clearDataOverrideInternal)
  }

  override fun setNamedBooleanOverride(booleanName: String, value: Boolean) {
    namedVariables.setOverride(booleanName, OverrideValue.BooleanValue(value), ::applyNamedOverride)
  }

  override fun clearNamedBooleanOverride(booleanName: String) {
    namedVariables.clearOverride(booleanName, ClearKind.BOOLEAN, ::clearIntegerOverrideInternal)
  }

  override fun setNamedIntegerOverride(integerName: String, value: Int) {
    namedVariables.setOverride(integerName, OverrideValue.IntValue(value), ::applyNamedOverride)
  }

  override fun clearNamedIntegerOverride(integerName: String) {
    namedVariables.clearOverride(integerName, ClearKind.INTEGER, ::clearIntegerOverrideInternal)
  }

  override fun setNamedFloatOverride(floatName: String, value: Float) {
    namedVariables.setOverride(floatName, OverrideValue.FloatValue(value), ::applyNamedOverride)
  }

  override fun clearNamedFloatOverride(floatName: String) {
    namedVariables.clearOverride(floatName, ClearKind.FLOAT, ::clearFloatOverrideInternal)
  }

  override fun setNamedLong(name: String, value: Long) {
    namedVariables.setOverride(name, OverrideValue.LongValue(value), ::applyNamedOverride)
  }

  override fun setNamedDataOverride(dataName: String, value: Any) {
    namedVariables.setOverride(dataName, OverrideValue.DataValue(value), ::applyNamedOverride)
  }

  override fun clearNamedDataOverride(dataName: String) {
    namedVariables.clearOverride(dataName, ClearKind.DATA, ::clearDataOverrideInternal)
  }

  override fun addCollection(id: Int, collection: ArrayAccess) {
    if (isInvalidMapKey(id)) return
    mRemoteComposeState.addCollection(id, collection)
    trackedKinds[id] = StateKind.COLLECTION
  }

  override fun putDataMap(id: Int, map: DataMap) {
    if (isInvalidMapKey(id)) return
    mRemoteComposeState.putDataMap(id, map)
    trackedKinds[id] = StateKind.DATA_MAP
  }

  override fun getDataMap(id: Int): DataMap? = mRemoteComposeState.getDataMap(id)

  override fun onRunAction(id: Int, metadata: String?) {
    onHostAction(HostActionEvent.IdAction(id, metadata ?: ""))
  }

  override fun runNamedAction(id: Int, value: Any?) {
    val name = getText(id) ?: return
    onHostAction(HostActionEvent.NamedAction(name, value))
  }

  override fun onPutObject(id: Int, value: Any?) {
    if (isInvalidMapKey(id)) return
    if (value is LongConstant) {
      val overridden = overriddenLongs[id]
      val stored = if (overridden != null) LongConstant(id, overridden) else value
      updateStateObject(id, stored)
      trackedKinds[id] = StateKind.LONG
      return
    }
    updateStateObject(id, value)
    if (value !is FontInfo) {
      trackedKinds[id] = StateKind.OBJECT
    }
  }

  override fun getObject(id: Int): Any? = mRemoteComposeState.getObject(id)

  override fun hapticEffect(type: Int) {
    onHaptic(type)
  }

  override fun onLoadBitmap(
    imageId: Int,
    encoding: Short,
    type: Short,
    width: Int,
    height: Int,
    bitmap: ByteArray?,
  ) {
    if (bitmap == null || isInvalidMapKey(imageId) || imageId in lockedDataOverrides) return
    val decoded = bitmapLoader.decode(encoding, type, width, height, bitmap) ?: return
    bitmaps[imageId] = decoded
    ensureStateContext()
    if (!mRemoteComposeState.containsId(imageId) || !isWithinOverrideBounds(imageId)) {
      mRemoteComposeState.cacheData(imageId, decoded)
    } else {
      mRemoteComposeState.updateData(imageId, decoded)
    }
    trackedKinds[imageId] = StateKind.BITMAP
  }

  override fun onLoadFont(id: Int, data: ByteArray?) {
    if (data == null || isInvalidMapKey(id)) return
    val copy = data.copyOf()
    fonts[id] = copy
    val existing = mRemoteComposeState.getObject(id)
    if (existing == null || existing is FontInfo) {
      superLoadFont(id, copy.copyOf())
    }
    trackedKinds[id] = StateKind.FONT
  }

  override fun onLoadText(id: Int, text: String?) {
    if (text == null || isInvalidMapKey(id) || id in lockedDataOverrides) return
    ensureStateContext()
    if (!mRemoteComposeState.containsId(id) || !isWithinOverrideBounds(id)) {
      mRemoteComposeState.cacheData(id, text)
    } else {
      mRemoteComposeState.updateData(id, text)
    }
    trackedKinds[id] = StateKind.TEXT
  }

  override fun getText(id: Int): String? = mRemoteComposeState.getFromId(id) as? String

  override fun loadFloat(id: Int, value: Float) {
    if (id in lockedFloatOverrides || !isWithinOverrideBounds(id)) return
    ensureStateContext()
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
    if (id in lockedIntOverrides || !isWithinOverrideBounds(id)) return
    ensureStateContext()
    mRemoteComposeState.updateInteger(id, value)
    trackedKinds[id] = StateKind.INTEGER
  }

  override fun overrideInteger(id: Int, value: Int) {
    if (!isWithinOverrideBounds(id)) return
    ensureStateContext()
    if (id !in lockedIntOverrides && mRemoteComposeState.getInteger(id) == value) {
      mRemoteComposeState.overrideInteger(id, if (value == 0) 1 else 0)
    }
    mRemoteComposeState.overrideInteger(id, value)
    lockedIntOverrides.add(id)
    trackedKinds[id] = StateKind.INTEGER
  }

  override fun overrideText(id: Int, valueId: Int) {
    val text = getText(valueId) ?: return
    overrideDataValue(id, text, StateKind.TEXT)
  }

  override fun loadAnimatedFloat(id: Int, animatedFloat: FloatExpression) {
    if (isInvalidMapKey(id)) return
    mRemoteComposeState.cacheData(id, animatedFloat)
    trackedKinds[id] = StateKind.DATA
  }

  override fun loadShader(id: Int, value: ShaderData) {
    if (isInvalidMapKey(id)) return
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

  override fun listensTo(id: Int, variableSupport: VariableSupport) {
    if (isInvalidMapKey(id)) return
    mRemoteComposeState.listenToVar(id, variableSupport)
  }

  override fun getListeners(id: Int): ArrayList<VariableSupport>? =
    mRemoteComposeState.getListeners(id)

  override fun markVariableDirty(id: Int) {
    ensureStateContext()
    mRemoteComposeState.markVariableDirty(id)
  }

  override fun updateOps(): Int = mRemoteComposeState.getOpsToUpdate(this, currentTime)

  override fun addTouchListener(touchExpression: TouchListener) {
    document?.addTouchListener(touchExpression)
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
   * Clears document-scoped variable registrations, bitmaps, fonts, tracked state IDs, and active ID
   * override locks. Host-configured pending named overrides are preserved so overrides configured
   * before `CoreDocument.initializeContext(context)` take effect when `loadVariableName` executes.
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
    bitmaps.clear()
    fonts.clear()
    trackedKinds.clear()
    lockedFloatOverrides.clear()
    lockedIntOverrides.clear()
    lockedDataOverrides.clear()
    overriddenLongs.clear()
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
  }

  private fun clearIntegerOverrideInternal(id: Int) {
    if (!isWithinOverrideBounds(id)) return
    ensureStateContext()
    lockedIntOverrides.remove(id)
    mRemoteComposeState.clearIntegerOverride(id)
  }

  private fun clearFloatOverrideInternal(id: Int) {
    if (!isWithinOverrideBounds(id)) return
    ensureStateContext()
    lockedFloatOverrides.remove(id)
    mRemoteComposeState.clearFloatOverride(id)
  }

  private fun readStateValue(id: Int, kind: StateKind): Any? =
    when (kind) {
      StateKind.FLOAT -> getFloat(id)
      StateKind.INTEGER -> getInteger(id)
      StateKind.COLOR -> getColor(id)
      StateKind.TEXT -> getText(id)
      StateKind.LONG -> getLong(id)
      StateKind.DATA -> mRemoteComposeState.getFromId(id)
      StateKind.BITMAP -> getBitmap(id)
      StateKind.SHADER -> getShader(id)
      StateKind.PATH -> getPathData(id)?.copyOf()
      StateKind.DATA_MAP -> getDataMap(id)
      StateKind.COLLECTION -> mRemoteComposeState.getArray(id)
      StateKind.OBJECT -> getObject(id)
      StateKind.FONT -> getFontData(id)
    }

  private fun ensureStateContext() {
    if (mRemoteComposeState.remoteContext == null) {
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
