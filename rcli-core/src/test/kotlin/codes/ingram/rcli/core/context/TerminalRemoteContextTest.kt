package codes.ingram.rcli.core.context

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.RemoteClock
import androidx.compose.remote.core.RemoteComposeBuffer
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.TouchListener
import androidx.compose.remote.core.VariableSupport
import androidx.compose.remote.core.operations.BitmapData
import androidx.compose.remote.core.operations.FloatExpression
import androidx.compose.remote.core.operations.HapticFeedback
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.operations.ShaderData
import androidx.compose.remote.core.operations.layout.Component
import androidx.compose.remote.core.operations.layout.modifiers.HostActionMetadataOperation
import androidx.compose.remote.core.operations.layout.modifiers.HostActionOperation
import androidx.compose.remote.core.operations.layout.modifiers.HostNamedActionOperation
import androidx.compose.remote.core.operations.utilities.ArrayAccess
import androidx.compose.remote.core.operations.utilities.DataMap
import androidx.compose.remote.core.types.LongConstant
import codes.ingram.rcli.core.events.HostActionEvent
import com.google.common.truth.Truth.assertThat
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import org.junit.jupiter.api.Test

class TerminalRemoteContextTest {

  @Test
  fun overrideFloat_blocksSubsequentLoadFloat_preservesOverriddenAndAllowsNonOverridden() {
    val context = TerminalRemoteContext()

    context.loadFloat(42, 1.0f)
    context.overrideFloat(42, 5.5f)
    context.loadFloat(42, 9.0f)

    // Zero-override before any loadFloat must still lock the override
    context.overrideFloat(43, 0.0f)
    context.loadFloat(43, 7.0f)

    // Negative control: non-overridden float updates normally
    context.loadFloat(44, 1.0f)
    context.loadFloat(44, 9.0f)

    assertThat(context.getFloat(42)).isEqualTo(5.5f)
    assertThat(context.mRemoteComposeState.isFloatOverridden(42)).isTrue()
    assertThat(context.getFloat(43)).isEqualTo(0.0f)
    assertThat(context.mRemoteComposeState.isFloatOverridden(43)).isTrue()
    assertThat(context.getFloat(44)).isEqualTo(9.0f)
    assertThat(context.mRemoteComposeState.isFloatOverridden(44)).isFalse()
  }

  @Test
  fun putObject_storedReplacedAndMissing_roundTripsThroughRemoteComposeState() {
    val context = TerminalRemoteContext()
    val payload = listOf("a", "b")

    context.putObject(50, payload)

    assertThat(context.getObject(50)).isSameInstanceAs(payload)
    assertThat(context.mRemoteComposeState.getObject(50)).isSameInstanceAs(payload)
    assertThat(context.getObject(51)).isNull()

    // Null clears slot cleanly via Java null-safe adapter
    context.putObject(50, null)
    assertThat(context.getObject(50)).isNull()
  }

  @Test
  fun listensTo_andMarkVariableDirty_notifiesOnlySubscribedListeners() {
    val context = TerminalRemoteContext()
    val listener = RecordingVariableSupport()

    context.listensTo(60, listener)

    assertThat(context.getListeners(60)).containsExactly(listener)
    assertThat(context.getListeners(61)).isNull()

    // Negative control: marking unrelated variable dirty must not notify listener on 60
    context.markVariableDirty(61)
    assertThat(listener.dirtyCount).isEqualTo(0)

    context.markVariableDirty(60)
    assertThat(listener.dirtyCount).isEqualTo(1)
  }

  @Test
  fun addCollection_validAndMissingId_exposesArrayThroughCollectionsAccess() {
    val context = TerminalRemoteContext()
    val values = floatArrayOf(10f, 20f, 30f)
    val collection =
      object : ArrayAccess {
        override fun getFloatValue(index: Int): Float = values[index]

        override fun getFloats(): FloatArray = values

        override fun getLength(): Int = values.size

        override fun getIntValue(index: Int): Int = values[index].toInt()
      }

    context.addCollection(70, collection)

    val access = context.collectionsAccess!!
    assertThat(access.getArray(70)).isSameInstanceAs(collection)
    assertThat(access.getFloatValue(70, 1)).isEqualTo(20f)
    assertThat(access.getListLength(70)).isEqualTo(3)
    // Negative control: unregistered collection ID returns null
    assertThat(access.getArray(71)).isNull()
  }

  @Test
  fun overrideText_resolvedAndUnresolvedValueId_overridesOrNoOpsCleanly() {
    val context = TerminalRemoteContext()

    context.loadText(10, "original")
    context.loadText(11, "replacement")
    context.overrideText(10, 11)
    context.loadText(10, "ignored-after-override")

    assertThat(context.getText(10)).isEqualTo("replacement")

    // Negative control: unresolved valueId leaves existing text intact without crashing
    context.overrideText(10, 999)
    assertThat(context.getText(10)).isEqualTo("replacement")
  }

  @Test
  fun overrides_atAndBeyondTenThousandBound_respectsBoundWithoutThrowing() {
    val context = TerminalRemoteContext()
    context.loadText(1, "override-text")

    // Upper valid bound (9999) succeeds for both float and integer overrides
    context.overrideFloat(9999, 3.5f)
    assertThat(context.getFloat(9999)).isEqualTo(3.5f)
    assertThat(context.mRemoteComposeState.isFloatOverridden(9999)).isTrue()

    context.overrideInteger(9999, 77)
    context.overrideText(9998, 1)

    assertThat(context.getInteger(9999)).isEqualTo(77)
    assertThat(context.getText(9998)).isEqualTo("override-text")

    // Out-of-bounds IDs (>= 10_000, < 0, and Int.MIN_VALUE map sentinel) are safely ignored
    context.overrideFloat(10_000, 9.9f)
    context.overrideInteger(10_000, 88)
    context.overrideText(10_000, 1)
    context.overrideFloat(-1, 4.2f)
    context.overrideInteger(-1, 55)
    context.overrideText(-1, 1)
    context.loadColor(Int.MIN_VALUE, 0xFF112233.toInt())
    context.setNamedColorOverride("badColorId", 0xFF445566.toInt())
    context.loadVariableName("badColorId", Int.MIN_VALUE, NamedVariable.COLOR_TYPE)
    context.loadFloat(Int.MIN_VALUE, 1.5f)
    context.loadInteger(Int.MIN_VALUE, 9)
    context.loadText(Int.MIN_VALUE, "ignored")
    context.putObject(Int.MIN_VALUE, "ignored")
    context.loadPathData(Int.MIN_VALUE, 0, floatArrayOf(1f))
    context.listensTo(Int.MIN_VALUE, RecordingVariableSupport())
    context.setNamedLong("badLongId", 123L)
    context.loadVariableName("badLongId", Int.MIN_VALUE, NamedVariable.LONG_TYPE)

    assertThat(context.getFloat(10_000)).isEqualTo(0f)
    assertThat(context.getInteger(10_000)).isEqualTo(0)
    assertThat(context.getText(10_000)).isNull()
    assertThat(context.snapshotState()).doesNotContainKey(10_000)
    assertThat(context.snapshotState()).doesNotContainKey(-1)
    assertThat(context.snapshotState()).doesNotContainKey(Int.MIN_VALUE)
  }

  @Test
  fun namedOverrides_setBeforeAndAfterRegistration_applyAndClearCleanly() {
    val context = TerminalRemoteContext()

    // Pre-registration overrides (including boolean=false before loadInteger(..., 1))
    context.setNamedStringOverride("title", "PreTitle")
    context.setNamedFloatOverride("alpha", 0.5f)
    context.setNamedBooleanOverride("visible", false)
    context.setNamedIntegerOverride("count", 12)
    context.setNamedColorOverride("accent", 0xFFAA00FF.toInt())
    context.setNamedLong("ts", 9_000_000_001L)
    context.setNamedDataOverride("custom", "data-val")

    context.loadVariableName("title", 100, NamedVariable.STRING_TYPE)
    context.loadVariableName("alpha", 101, NamedVariable.FLOAT_TYPE)
    context.loadVariableName("visible", 102, NamedVariable.INT_TYPE)
    context.loadVariableName("count", 103, NamedVariable.INT_TYPE)
    context.loadVariableName("accent", 104, NamedVariable.COLOR_TYPE)
    context.loadVariableName("ts", 105, NamedVariable.LONG_TYPE)
    context.loadVariableName("custom", 106, NamedVariable.IMAGE_TYPE)

    // Subsequent document loads must not overwrite locked overrides
    context.loadText(100, "DocTitle")
    context.loadFloat(101, 1.0f)
    context.loadInteger(102, 1)
    context.loadInteger(103, 1)
    context.loadColor(104, 0xFF000000.toInt())
    LongConstant(105, 42L).apply(context)

    assertThat(context.getText(100)).isEqualTo("PreTitle")
    assertThat(context.getFloat(101)).isEqualTo(0.5f)
    assertThat(context.getInteger(102)).isEqualTo(0)
    assertThat(context.getInteger(103)).isEqualTo(12)
    assertThat(context.getColor(104)).isEqualTo(0xFFAA00FF.toInt())
    assertThat(context.getLong(105)).isEqualTo(9_000_000_001L)
    assertThat(context.mRemoteComposeState.getFromId(106)).isEqualTo("data-val")

    // Post-registration override update + clear lets document loads succeed again
    context.setNamedStringOverride("title", "PostTitle")
    assertThat(context.getText(100)).isEqualTo("PostTitle")

    context.clearNamedStringOverride("title")
    context.clearNamedFloatOverride("alpha")
    context.clearNamedBooleanOverride("visible")
    context.clearNamedIntegerOverride("count")
    context.clearNamedDataOverride("custom")

    context.loadText(100, "DocTitle")
    context.loadFloat(101, 1.0f)
    context.loadInteger(102, 1)
    context.loadInteger(103, 99)
    context.loadText(106, "restored")

    assertThat(context.getText(100)).isEqualTo("DocTitle")
    assertThat(context.getFloat(101)).isEqualTo(1.0f)
    assertThat(context.getInteger(102)).isEqualTo(1)
    assertThat(context.getInteger(103)).isEqualTo(99)
    assertThat(context.getText(106)).isEqualTo("restored")
  }

  @Test
  fun namedOverrides_setBeforeCoreDocumentInitializeContext_surviveInitAndApply() {
    val buffer = RemoteComposeBuffer()
    buffer.header(100, 100, 1f, 0L)
    buffer.addText(42, "DefaultGreeting")
    buffer.setNamedVariable(42, "greeting", NamedVariable.STRING_TYPE)
    buffer.addFloat(43, 1.0f)
    buffer.setNamedVariable(43, "scale", NamedVariable.FLOAT_TYPE)
    val bytes = buffer.buffer.buffer.copyOf(buffer.buffer.size)

    val document = CoreDocument(RemoteClock.SYSTEM)
    document.initFromBuffer(RemoteComposeBuffer.fromInputStream(ByteArrayInputStream(bytes)))

    val context = TerminalRemoteContext(clock = RemoteClock.SYSTEM)
    context.setNamedStringOverride("greeting", "TerminalHello")
    context.setNamedFloatOverride("scale", 2.5f)

    document.initializeContext(context)

    assertThat(context.getText(42)).isEqualTo("TerminalHello")
    assertThat(context.getFloat(43)).isEqualTo(2.5f)
  }

  @Test
  fun nullSafeAdapter_nullJavaInputs_handledWithoutThrowing() {
    val events = mutableListOf<HostActionEvent>()
    val document = CoreDocument(RemoteClock.SYSTEM)
    val context = TerminalRemoteContext(onHostAction = { events.add(it) })
    context.setDocument(document)

    context.loadText(80, "kept")
    JavaNullCallerHelper.invokeAllReferenceMethodsWithNull(context)

    assertThat(context.getText(80)).isEqualTo("kept")
    assertThat(events).containsExactly(HostActionEvent.IdAction(7, ""))
    assertThat(context.getBitmap(81)).isNull()
    assertThat(context.getPathData(82)).isNull()
    assertThat(context.getFontData(83)).isNull()
    assertThat(context.getShader(10)).isNull()
    assertThat(context.collectionsAccess!!.getArray(11)).isNull()
    assertThat(context.getDataMap(12)).isNull()
    assertThat(context.getListeners(14)).isNull()
    assertThat(document.hasTouchListener()).isFalse()
    assertThat(context.snapshotState()).doesNotContainKey(15)
  }

  @Test
  fun loadBitmap_validAndCorruptPayload_storesDecodedOrReturnsNull() {
    val context = TerminalRemoteContext()
    val image = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB)
    image.setRGB(0, 0, 0xFF336699.toInt())
    val pngOut = ByteArrayOutputStream()
    ImageIO.write(image, "png", pngOut)

    context.loadBitmap(
      200,
      BitmapData.ENCODING_INLINE,
      BitmapData.TYPE_PNG_8888,
      1,
      1,
      pngOut.toByteArray(),
    )
    context.loadBitmap(
      201,
      BitmapData.ENCODING_INLINE,
      BitmapData.TYPE_PNG,
      1,
      1,
      byteArrayOf(0, 1, 2),
    )

    val bitmap = context.getBitmap(200)
    assertThat(bitmap).isNotNull()
    assertThat(bitmap!!.getPixel(0, 0)).isEqualTo(0xFF336699.toInt())
    assertThat(context.getBitmap(201)).isNull()
  }

  @Test
  fun loadFont_validAndMissingId_returnsDefensiveCopyOrNull() {
    val context = TerminalRemoteContext()
    val fontBytes = byteArrayOf(0x00, 0x01, 0x00, 0x00, 0x42)

    context.loadFont(300, fontBytes)
    fontBytes[4] = 0x7F

    val loaded = context.getFontData(300)
    assertThat(loaded).isEqualTo(byteArrayOf(0x00, 0x01, 0x00, 0x00, 0x42))
    loaded!![4] = 0x10
    val fontInfo = context.getObject(300) as RemoteContext.FontInfo
    fontInfo.mFontData[4] = 0x22
    assertThat(context.getFontData(300)).isEqualTo(byteArrayOf(0x00, 0x01, 0x00, 0x00, 0x42))
    assertThat(context.getFontData(301)).isNull()
  }

  @Test
  fun loadPathShaderDataMapAnimatedFloatAndLong_roundTrip_returnsExpectedValues() {
    val context = TerminalRemoteContext()

    val path = floatArrayOf(1f, 2f, 3f)
    context.loadPathData(400, 1, path)
    assertThat(context.getPathData(400)).isEqualTo(path)
    assertThat(context.mRemoteComposeState.getPathWinding(400)).isEqualTo(1)
    assertThat(context.getPathData(401)).isNull()

    val shader = ShaderData(410, 411, null, null, null)
    context.loadShader(410, shader)
    assertThat(context.getShader(410)).isSameInstanceAs(shader)
    assertThat(context.getShader(411)).isNull()

    val dataMap = DataMap(arrayOf("k"), byteArrayOf(0), intArrayOf(1))
    context.putDataMap(420, dataMap)
    assertThat(context.getDataMap(420)).isSameInstanceAs(dataMap)
    assertThat(context.getDataMap(421)).isNull()

    val expr = FloatExpression(430, floatArrayOf(2.0f, 3.0f), null)
    context.loadAnimatedFloat(430, expr)
    assertThat(context.mRemoteComposeState.getFromId(430)).isSameInstanceAs(expr)

    LongConstant(440, 123_456_789_012L).apply(context)
    context.putObject(441, "not-a-long")
    assertThat(context.getLong(440)).isEqualTo(123_456_789_012L)
    assertThat(context.getLong(441)).isEqualTo(0L)
    assertThat(context.getLong(442)).isEqualTo(0L)
  }

  @Test
  fun hostActionsHapticAndClickArea_operationsExecuted_dispatchesEventsAndRegistersClickArea() {
    val hostActions = mutableListOf<HostActionEvent>()
    val haptics = mutableListOf<Int>()
    val document = CoreDocument(RemoteClock.SYSTEM)
    val context =
      TerminalRemoteContext(
        clock = RemoteClock.SYSTEM,
        onHostAction = { hostActions.add(it) },
        onHaptic = { haptics.add(it) },
      )
    context.setDocument(document)

    context.loadText(500, "meta-info")
    context.loadText(501, "submitForm")
    context.loadInteger(502, 42)
    context.loadText(503, "ButtonLabel")

    HostActionOperation(11).runAction(context, document)
    HostActionMetadataOperation(12, 500).runAction(context, document)
    HostNamedActionOperation(501, HostNamedActionOperation.INT_TYPE, 502)
      .runAction(context, document)
    // Negative control: unresolved named action text ID emits nothing
    HostNamedActionOperation(999, HostNamedActionOperation.NONE_TYPE, -1)
      .runAction(context, document)
    HapticFeedback(3).apply(context)

    context.addClickArea(77, 503, 0f, 0f, 50f, 20f, 500)

    assertThat(hostActions)
      .containsExactly(
        HostActionEvent.IdAction(11, ""),
        HostActionEvent.IdAction(12, "meta-info"),
        HostActionEvent.NamedAction("submitForm", 42),
      )
      .inOrder()
    assertThat(haptics).containsExactly(3)
    assertThat(document.clickAreas).hasSize(1)
    val clickArea = document.clickAreas.single()
    assertThat(clickArea.id).isEqualTo(77)
    assertThat(clickArea.contentDescription).isEqualTo("ButtonLabel")
    assertThat(clickArea.metadata).isEqualTo("meta-info")
  }

  @Test
  fun updateOps_withoutAndWithTimeListeners_returnsExpectedDelayMs() {
    val context = TerminalRemoteContext()
    context.currentTime = 1_250L
    val noopListener = RecordingVariableSupport()

    // Negative control: no listeners -> -1 (no repaint scheduled)
    assertThat(context.updateOps()).isEqualTo(-1)

    // Second-level listener -> 1002 - (1250 % 1000) = 752 ms
    context.listensTo(RemoteContext.ID_TIME_IN_SEC, noopListener)
    assertThat(context.updateOps()).isEqualTo(752)

    // Continuous listener -> immediate next frame (1)
    context.listensTo(RemoteContext.ID_CONTINUOUS_SEC, noopListener)
    assertThat(context.updateOps()).isEqualTo(1)
  }

  @Test
  fun snapshotState_mixedTypesAndOverrides_sortedDeterministicallyWithLiveValues() {
    val context = TerminalRemoteContext()
    context.loadText(100, "initial")
    context.loadVariableName("msg", 100, NamedVariable.STRING_TYPE)
    context.loadFloat(5, 1.25f)
    context.loadColor(42, 0xFF123456.toInt())
    context.loadPathData(12, 0, floatArrayOf(1f, 2f))

    context.setNamedStringOverride("msg", "overridden")

    val snapshot = context.snapshotState()
    assertThat(snapshot.keys.toList()).containsExactly(5, 12, 42, 100).inOrder()
    assertThat(snapshot[5]).isEqualTo(1.25f)
    assertThat(snapshot[42]).isEqualTo(0xFF123456.toInt())
    assertThat(snapshot[100]).isEqualTo("overridden")

    // Mutating returned FloatArray copy must not corrupt context state
    val pathCopy = snapshot[12] as FloatArray
    pathCopy[0] = 999f
    assertThat(context.getPathData(12)!![0]).isEqualTo(1f)
  }

  @Test
  fun clearVariables_afterLoadingState_clearsCachesForReload() {
    val context = TerminalRemoteContext()
    val rawBitmap = byteArrayOf(0xFF.toByte(), 0x10, 0x20, 0x30)

    context.loadText(10, "stale")
    context.loadFont(11, byteArrayOf(1, 2, 3))
    context.loadBitmap(12, BitmapData.ENCODING_INLINE, BitmapData.TYPE_RAW8888, 1, 1, rawBitmap)

    assertThat(context.snapshotState()).isNotEmpty()
    assertThat(context.getBitmap(12)).isNotNull()
    assertThat(context.getFontData(11)).isNotNull()

    context.clearVariables()
    context.mRemoteComposeState.reset()

    assertThat(context.snapshotState()).isEmpty()
    assertThat(context.getBitmap(12)).isNull()
    assertThat(context.getFontData(11)).isNull()
  }

  @Test
  fun namedOverrides_preRegisteredFloatWithSameNameStringFirst_preservesStringAndSnapshot() {
    val buffer = RemoteComposeBuffer()
    buffer.header(100, 100, 1f, 0L)
    buffer.addText(50, "OriginalStr")
    buffer.setNamedVariable(50, "shared", NamedVariable.STRING_TYPE)
    buffer.addFloat(51, 1.0f)
    buffer.setNamedVariable(51, "shared", NamedVariable.FLOAT_TYPE)
    val bytes = buffer.buffer.buffer.copyOf(buffer.buffer.size)

    val document = CoreDocument(RemoteClock.SYSTEM)
    document.initFromBuffer(RemoteComposeBuffer.fromInputStream(ByteArrayInputStream(bytes)))

    val context = TerminalRemoteContext(clock = RemoteClock.SYSTEM)
    context.setNamedFloatOverride("shared", 3.5f)
    document.initializeContext(context)

    assertThat(context.getText(50)).isEqualTo("OriginalStr")
    assertThat(context.snapshotState()[50]).isEqualTo("OriginalStr")
    assertThat(context.mRemoteComposeState.isFloatOverridden(50)).isFalse()
    assertThat(context.getFloat(50)).isEqualTo(0f)
    assertThat(context.getFloat(51)).isEqualTo(3.5f)
    assertThat(context.snapshotState()[51]).isEqualTo(3.5f)

    // Mismatched string clear must not clear the float override on ID 51
    context.clearNamedStringOverride("shared")
    assertThat(context.mRemoteComposeState.isFloatOverridden(51)).isTrue()
    assertThat(context.getFloat(51)).isEqualTo(3.5f)
  }

  @Test
  fun setNamedLong_coreDocumentReusedOnFreshContext_doesNotMutateDocumentLongConstant() {
    val buffer = RemoteComposeBuffer()
    buffer.header(100, 100, 1f, 0L)
    buffer.addLong(46, 12_345L)
    buffer.setNamedVariable(46, "epoch", NamedVariable.LONG_TYPE)
    val bytes = buffer.buffer.buffer.copyOf(buffer.buffer.size)

    val document = CoreDocument(RemoteClock.SYSTEM)
    document.initFromBuffer(RemoteComposeBuffer.fromInputStream(ByteArrayInputStream(bytes)))

    val overriddenContext = TerminalRemoteContext(clock = RemoteClock.SYSTEM)
    overriddenContext.setNamedLong("epoch", 99_999L)
    document.initializeContext(overriddenContext)
    assertThat(overriddenContext.getLong(46)).isEqualTo(99_999L)

    overriddenContext.setNamedLong("epoch", 77_777L)
    assertThat(overriddenContext.getLong(46)).isEqualTo(77_777L)

    // Reusing the same CoreDocument on a fresh context with no overrides must read 12_345L
    val freshContext = TerminalRemoteContext(clock = RemoteClock.SYSTEM)
    document.initializeContext(freshContext)
    assertThat(freshContext.getLong(46)).isEqualTo(12_345L)

    // Listener notification must still fire after mRemoteComposeState.reset() nulls remoteContext
    val listener = RecordingVariableSupport()
    freshContext.mRemoteComposeState.reset()
    freshContext.listensTo(820, listener)
    freshContext.loadVariableName("ts", 820, NamedVariable.LONG_TYPE)
    freshContext.setNamedLong("ts", 999L)
    assertThat(listener.dirtyCount).isEqualTo(1)
  }

  @Test
  fun clearVariables_withoutStateReset_clearsStaleOverrideFlagsAndRebindsPending() {
    val context = TerminalRemoteContext()
    context.setNamedStringOverride("s", "persist-s")
    context.setNamedFloatOverride("f", 12.5f)
    context.setNamedIntegerOverride("i", 88)
    context.setNamedColorOverride("c", 0xFF123456.toInt())

    context.loadVariableName("s", 600, NamedVariable.STRING_TYPE)
    context.loadVariableName("f", 601, NamedVariable.FLOAT_TYPE)
    context.loadVariableName("i", 602, NamedVariable.INT_TYPE)
    context.loadVariableName("c", 603, NamedVariable.COLOR_TYPE)

    // Call clearVariables() WITHOUT mRemoteComposeState.reset()
    context.clearVariables()

    // Pending overrides re-bind cleanly to new IDs 700..703
    context.loadVariableName("s", 700, NamedVariable.STRING_TYPE)
    context.loadVariableName("f", 701, NamedVariable.FLOAT_TYPE)
    context.loadVariableName("i", 702, NamedVariable.INT_TYPE)
    context.loadVariableName("c", 703, NamedVariable.COLOR_TYPE)
    assertThat(context.getText(700)).isEqualTo("persist-s")
    assertThat(context.getFloat(701)).isEqualTo(12.5f)
    assertThat(context.getInteger(702)).isEqualTo(88)
    assertThat(context.getColor(703)).isEqualTo(0xFF123456.toInt())

    // Recycled IDs 600..603 must accept unrelated loads without stale override flags blocking them
    context.loadText(600, "unrelated-s")
    context.loadFloat(601, 3.5f)
    context.loadInteger(602, 42)
    context.loadColor(603, 0xFFABCDEF.toInt())
    assertThat(context.getText(600)).isEqualTo("unrelated-s")
    assertThat(context.getFloat(601)).isEqualTo(3.5f)
    assertThat(context.getInteger(602)).isEqualTo(42)
    assertThat(context.getColor(603)).isEqualTo(0xFFABCDEF.toInt())
  }

  @Test
  fun loadBitmap_lockedDataOverride_doesNotOverwriteBitmapOrSnapshot() {
    val context = TerminalRemoteContext()
    context.setNamedDataOverride("img", "override-sentinel")
    context.loadVariableName("img", 60, NamedVariable.IMAGE_TYPE)
    context.loadBitmap(
      60,
      BitmapData.ENCODING_INLINE,
      BitmapData.TYPE_RAW8,
      1,
      1,
      byteArrayOf(0xFF.toByte()),
    )

    assertThat(context.mRemoteComposeState.getFromId(60)).isEqualTo("override-sentinel")
    assertThat(context.getBitmap(60)).isNull()
    assertThat(context.snapshotState()[60]).isEqualTo("override-sentinel")

    // Positive control: DecodedBitmap data override is preserved across subsequent loadBitmap
    val overrideBitmap = DecodedBitmap(1, 1, intArrayOf(0xFF112233.toInt()))
    context.setNamedDataOverride("img2", overrideBitmap)
    context.loadVariableName("img2", 61, NamedVariable.IMAGE_TYPE)
    context.loadBitmap(
      61,
      BitmapData.ENCODING_INLINE,
      BitmapData.TYPE_RAW8,
      1,
      1,
      byteArrayOf(0x00),
    )

    assertThat(context.getBitmap(61)).isEqualTo(overrideBitmap)
    assertThat(context.snapshotState()[61]).isEqualTo(overrideBitmap)
  }

  @Test
  fun overrideIntegerAndData_zeroOrSameReference_armsStateOverrideAndNotifiesListeners() {
    val context = TerminalRemoteContext()
    val observedZeroInts = mutableListOf<Int>()
    val intListener = RecordingVariableSupport { observedZeroInts.add(context.getInteger(47)) }
    context.loadFloat(47, 0.75f)
    context.listensTo(47, intListener)
    context.overrideInteger(47, 0)

    assertThat(context.getInteger(47)).isEqualTo(0)
    assertThat(context.getFloat(47)).isEqualTo(0f)
    assertThat(intListener.dirtyCount).isEqualTo(1)
    assertThat(observedZeroInts).containsExactly(0)
    context.mRemoteComposeState.updateInteger(47, 99)
    assertThat(context.getInteger(47)).isEqualTo(0)

    // Non-zero same-value overrideInteger also notifies once with only the true value
    val observedFortyTwo = mutableListOf<Int>()
    val nonZeroListener = RecordingVariableSupport { observedFortyTwo.add(context.getInteger(46)) }
    context.loadInteger(46, 42)
    context.listensTo(46, nonZeroListener)
    context.overrideInteger(46, 42)
    assertThat(nonZeroListener.dirtyCount).isEqualTo(1)
    assertThat(observedFortyTwo).containsExactly(42)
    context.mRemoteComposeState.updateInteger(46, 99)
    assertThat(context.getInteger(46)).isEqualTo(42)

    // Same-reference data override must still arm mDataOverride and notify listeners once
    val dataListener = RecordingVariableSupport()
    val shared = "same"
    context.loadText(48, shared)
    context.listensTo(48, dataListener)
    context.loadVariableName("msg", 48, NamedVariable.STRING_TYPE)
    context.setNamedStringOverride("msg", shared)

    assertThat(dataListener.dirtyCount).isEqualTo(1)
    context.mRemoteComposeState.updateData(48, "directChanged")
    assertThat(context.getText(48)).isEqualTo("same")

    // After standalone mRemoteComposeState.reset(), overrideFloat re-attaches context and notifies
    val resetListener = RecordingVariableSupport()
    context.mRemoteComposeState.reset()
    context.listensTo(49, resetListener)
    context.overrideFloat(49, 2.5f)
    assertThat(resetListener.dirtyCount).isEqualTo(1)
  }

  @Test
  fun namedOverrides_sameNameMultiTypeAndDataOverride_preservesAllAndProtectsPrimitives() {
    val buffer = RemoteComposeBuffer()
    buffer.header(100, 100, 1f, 0L)
    buffer.addText(50, "origStr")
    buffer.setNamedVariable(50, "multi", NamedVariable.STRING_TYPE)
    buffer.addFloat(51, 1.0f)
    buffer.setNamedVariable(51, "multi", NamedVariable.FLOAT_TYPE)
    buffer.addInteger(52, 7)
    buffer.setNamedVariable(52, "multi", NamedVariable.INT_TYPE)
    buffer.addColor(53, 0xFF111111.toInt())
    buffer.setNamedVariable(53, "multi", NamedVariable.COLOR_TYPE)
    buffer.addLong(54, 1L)
    buffer.setNamedVariable(54, "multi", NamedVariable.LONG_TYPE)
    val bytes = buffer.buffer.buffer.copyOf(buffer.buffer.size)

    val document = CoreDocument(RemoteClock.SYSTEM)
    document.initFromBuffer(RemoteComposeBuffer.fromInputStream(ByteArrayInputStream(bytes)))

    val context = TerminalRemoteContext(clock = RemoteClock.SYSTEM)
    context.setNamedStringOverride("multi", "ovStr")
    context.setNamedFloatOverride("multi", 9.25f)
    context.setNamedIntegerOverride("multi", 42)
    context.setNamedColorOverride("multi", 0xFFABCDEF.toInt())
    context.setNamedLong("multi", 999_999L)

    // Pre-registration and reload after clearVariables() both apply all 5 types
    repeat(2) {
      document.initializeContext(context)
      assertThat(context.getText(50)).isEqualTo("ovStr")
      assertThat(context.getFloat(51)).isEqualTo(9.25f)
      assertThat(context.getInteger(52)).isEqualTo(42)
      assertThat(context.getColor(53)).isEqualTo(0xFFABCDEF.toInt())
      assertThat(context.getLong(54)).isEqualTo(999_999L)
    }

    // Data override on name sharing FLOAT_TYPE + IMAGE_TYPE must not corrupt float snapshotState
    val overrideBitmap = DecodedBitmap(1, 1, intArrayOf(0xFF112233.toInt()))
    context.loadFloat(60, 2.5f)
    context.loadVariableName("item", 60, NamedVariable.FLOAT_TYPE)
    context.loadBitmap(
      61,
      BitmapData.ENCODING_INLINE,
      BitmapData.TYPE_RAW8,
      1,
      1,
      byteArrayOf(0x10),
    )
    context.loadVariableName("item", 61, NamedVariable.IMAGE_TYPE)
    context.setNamedFloatOverride("item", 9.5f)
    context.setNamedDataOverride("item", overrideBitmap)

    assertThat(context.getFloat(60)).isEqualTo(9.5f)
    assertThat(context.snapshotState()[60]).isEqualTo(9.5f)
    assertThat(context.getBitmap(61)).isEqualTo(overrideBitmap)
  }

  @Test
  fun getBitmap_clearedOverwrittenResetOrDirectOverride_returnsNullWithoutStaleLeak() {
    val context = TerminalRemoteContext()
    val pixel = byteArrayOf(0xFF.toByte())

    // 1. After clearNamedDataOverride when state holds non-bitmap data
    context.loadBitmap(62, BitmapData.ENCODING_INLINE, BitmapData.TYPE_RAW8, 1, 1, pixel)
    context.loadVariableName("imgC", 62, NamedVariable.IMAGE_TYPE)
    context.setNamedDataOverride("imgC", "non-bitmap")
    context.clearNamedDataOverride("imgC")
    assertThat(context.getBitmap(62)).isNull()

    // 2. After loadText overwrites the same ID
    context.loadBitmap(63, BitmapData.ENCODING_INLINE, BitmapData.TYPE_RAW8, 1, 1, pixel)
    context.loadText(63, "replaced-by-text")
    assertThat(context.getBitmap(63)).isNull()

    // 3. After standalone mRemoteComposeState.reset()
    context.loadBitmap(64, BitmapData.ENCODING_INLINE, BitmapData.TYPE_RAW8, 1, 1, pixel)
    context.mRemoteComposeState.reset()
    assertThat(context.getBitmap(64)).isNull()

    // 4. After direct mRemoteComposeState.overrideData + loadBitmap
    context.mRemoteComposeState.overrideData(65, "direct-override")
    context.loadBitmap(65, BitmapData.ENCODING_INLINE, BitmapData.TYPE_RAW8, 1, 1, pixel)
    assertThat(context.getBitmap(65)).isNull()
    assertThat(context.mRemoteComposeState.getFromId(65)).isEqualTo("direct-override")
    assertThat(context.snapshotState()).doesNotContainKey(65)
  }

  @Test
  fun overrideIntegerAndData_afterStandaloneStateReset_rearmsOverridesCleanly() {
    val context = TerminalRemoteContext()

    context.overrideInteger(50, 0)
    context.mRemoteComposeState.reset()
    context.overrideInteger(50, 0)
    context.mRemoteComposeState.updateInteger(50, 99)
    assertThat(context.getInteger(50)).isEqualTo(0)

    val sameRef = "same"
    context.loadText(51, sameRef)
    context.loadVariableName("sameKey", 51, NamedVariable.STRING_TYPE)
    context.setNamedStringOverride("sameKey", sameRef)

    context.mRemoteComposeState.reset()
    context.loadText(51, sameRef)
    context.setNamedStringOverride("sameKey", sameRef)
    context.mRemoteComposeState.updateData(51, "changed")
    assertThat(context.getText(51)).isEqualTo("same")
  }

  @Test
  fun addTouchListener_attachedAndDetachedDocument_delegatesOrNoOpsCleanly() {
    val context = TerminalRemoteContext()
    val listener = RecordingTouchListener()

    // Negative control: detached document is a clean no-op
    context.addTouchListener(listener)
    assertThat(listener.downCoords).isNull()

    val document = CoreDocument(RemoteClock.SYSTEM)
    context.setDocument(document)
    context.addTouchListener(listener)

    assertThat(document.hasTouchListener()).isTrue()
    document.touchDown(context, 12f, 34f)
    assertThat(listener.downCoords).isEqualTo(12f to 34f)
  }

  private class RecordingTouchListener : TouchListener {
    var downCoords: Pair<Float, Float>? = null
      private set

    override fun touchDown(context: RemoteContext, x: Float, y: Float) {
      downCoords = x to y
    }

    override fun touchUp(context: RemoteContext, x: Float, y: Float, dx: Float, dy: Float) = Unit

    override fun touchDrag(context: RemoteContext, x: Float, y: Float) = Unit

    override fun setComponent(component: Component?) = Unit
  }

  private class RecordingVariableSupport(private val onDirty: () -> Unit = {}) : VariableSupport {
    var dirtyCount: Int = 0
      private set

    override fun updateVariables(context: RemoteContext) = Unit

    override fun markDirty() {
      dirtyCount++
      onDirty()
    }

    override fun registerListening(context: RemoteContext) = Unit
  }
}
