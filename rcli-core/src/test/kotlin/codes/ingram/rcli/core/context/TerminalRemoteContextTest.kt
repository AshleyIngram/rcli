package codes.ingram.rcli.core.context

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.RemoteClock
import androidx.compose.remote.core.RemoteComposeBuffer
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.VariableSupport
import androidx.compose.remote.core.operations.BitmapData
import androidx.compose.remote.core.operations.FloatExpression
import androidx.compose.remote.core.operations.HapticFeedback
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.operations.ShaderData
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

    // Upper valid bound (9999) succeeds
    context.overrideFloat(9999, 3.5f)
    context.overrideInteger(9999, 77)
    context.overrideText(9998, 1)

    assertThat(context.getInteger(9999)).isEqualTo(77)
    assertThat(context.getText(9998)).isEqualTo("override-text")

    // Out-of-bounds IDs (>= 10_000 and < 0) are safely ignored without throwing or polluting state
    context.overrideFloat(10_000, 9.9f)
    context.overrideInteger(10_000, 88)
    context.overrideText(10_000, 1)
    context.overrideFloat(-1, 4.2f)
    context.overrideInteger(-1, 55)
    context.overrideText(-1, 1)

    assertThat(context.getFloat(10_000)).isEqualTo(0f)
    assertThat(context.getInteger(10_000)).isEqualTo(0)
    assertThat(context.getText(10_000)).isNull()
    assertThat(context.snapshotState()).doesNotContainKey(10_000)
    assertThat(context.snapshotState()).doesNotContainKey(-1)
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
    val context = TerminalRemoteContext(onHostAction = { events.add(it) })

    context.loadText(80, "kept")
    context.loadText(80, null)
    context.runAction(7, null)
    context.loadBitmap(81, BitmapData.ENCODING_INLINE, BitmapData.TYPE_PNG, 1, 1, null)
    context.loadPathData(82, 0, null)
    context.loadFont(83, null)

    assertThat(context.getText(80)).isEqualTo("kept")
    assertThat(events).containsExactly(HostActionEvent.IdAction(7, ""))
    assertThat(context.getBitmap(81)).isNull()
    assertThat(context.getPathData(82)).isNull()
    assertThat(context.getFontData(83)).isNull()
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

  private class RecordingVariableSupport : VariableSupport {
    var dirtyCount: Int = 0
      private set

    override fun updateVariables(context: RemoteContext) = Unit

    override fun markDirty() {
      dirtyCount++
    }

    override fun registerListening(context: RemoteContext) = Unit
  }
}
