package codes.ingram.rcli.conformance.tier1

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.RemoteComposeBuffer
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.VariableSupport
import androidx.compose.remote.core.operations.DataListFloat
import androidx.compose.remote.core.operations.FloatExpression
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.operations.ShaderData
import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.utilities.AnimatedFloatExpression
import androidx.compose.remote.core.operations.utilities.DataMap
import androidx.compose.remote.core.types.LongConstant
import androidx.compose.remote.creation.RemoteComposeContext
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.util.Locale
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class ReferenceHeadlessRemoteContextTest {
  @Test
  fun overrideFloat_fractionalValue_storesFloatWithoutTruncatingToInt() {
    val context = ReferenceHeadlessRemoteContext()
    context.loadFloat(42, 1.0f)
    context.loadFloat(43, 1.0f)

    context.overrideFloat(42, 3.75f)
    assertThat(context.getFloat(42)).isEqualTo(3.75f)

    // Subsequent loadFloat is blocked while override is active.
    context.loadFloat(42, 9.25f)
    assertThat(context.getFloat(42)).isEqualTo(3.75f)

    // Negative control: un-overridden variable updates normally.
    context.loadFloat(43, 9.25f)
    assertThat(context.getFloat(43)).isEqualTo(9.25f)
  }

  @Test
  fun putObject_arbitraryValue_retrievableViaGetObject() {
    val context = ReferenceHeadlessRemoteContext()
    val payload = listOf("a", "b")

    context.putObject(50, payload)

    assertThat(context.getObject(50)).isSameInstanceAs(payload)
    // Negative control: untouched ID returns null.
    assertThat(context.getObject(51)).isNull()
  }

  @Test
  fun listensTo_dirtyNotification_tracksAndNotifiesVariableSupport() {
    val context = ReferenceHeadlessRemoteContext()
    val listener = CountingVariableSupport()

    context.listensTo(60, listener)

    assertThat(context.getListeners(60)).containsExactly(listener)
    assertThat(context.getListeners(61)).isNull()

    context.markVariableDirty(60)
    assertThat(listener.dirtyCount).isEqualTo(1)

    context.loadFloat(60, 12.5f)
    assertThat(listener.dirtyCount).isEqualTo(2)

    // Negative control: marking an unrelated variable dirty does not notify listener on ID 60.
    context.markVariableDirty(61)
    assertThat(listener.dirtyCount).isEqualTo(2)
  }

  @Test
  fun addCollection_arrayAccess_accessibleViaCollectionsAccess() {
    val context = ReferenceHeadlessRemoteContext()
    val list = DataListFloat(70, floatArrayOf(1.5f, 2.5f, 3.5f))

    context.addCollection(70, list)

    val collections = checkNotNull(context.collectionsAccess)
    assertThat(collections.getListLength(70)).isEqualTo(3)
    assertThat(collections.getFloatValue(70, 1)).isEqualTo(2.5f)
    assertThat(collections.getFloats(70)).isEqualTo(floatArrayOf(1.5f, 2.5f, 3.5f))

    // Negative control: unregistered collection ID returns empty defaults.
    assertThat(collections.getListLength(71)).isEqualTo(0)
    assertThat(collections.getFloats(71)).isNull()
  }

  @Test
  fun overrideText_existingAndMissingValueId_overridesOnlyWhenSourceExists() {
    val context = ReferenceHeadlessRemoteContext()
    context.loadText(80, "original")
    context.loadText(81, "replacement")

    context.overrideText(80, 81)
    assertThat(context.getText(80)).isEqualTo("replacement")

    context.loadText(80, "ignoredWhileOverridden")
    assertThat(context.getText(80)).isEqualTo("replacement")

    // Negative control: missing source valueId leaves target untouched and does not throw.
    context.overrideText(80, 999)
    assertThat(context.getText(80)).isEqualTo("replacement")
    context.overrideText(82, 999)
    assertThat(context.getText(82)).isNull()
  }

  @Test
  fun namedOverrides_appliedAfterLoadVariableName_overrideAndClearCleanly() {
    val context = ReferenceHeadlessRemoteContext()
    registerBaseNamedVariables(context)

    context.setNamedStringOverride("title", "Overridden")
    context.setNamedFloatOverride("ratio", 4.25f)
    context.setNamedIntegerOverride("count", 99)
    context.setNamedBooleanOverride("enabled", true)
    context.setNamedColorOverride("accent", 0xFF00FF00.toInt())
    context.setNamedLong("timestamp", 9_876_543_210L)
    val overrideData = mapOf("k" to 2)
    context.setNamedDataOverride("blob", overrideData)

    assertThat(context.getText(100)).isEqualTo("Overridden")
    assertThat(context.getFloat(101)).isEqualTo(4.25f)
    assertThat(context.getInteger(102)).isEqualTo(99)
    assertThat(context.getInteger(103)).isEqualTo(1)
    assertThat(context.getColor(104)).isEqualTo(0xFF00FF00.toInt())
    assertThat(context.getLong(105)).isEqualTo(9_876_543_210L)
    assertThat(context.getObject(105)).isInstanceOf(LongConstant::class.java)
    assertThat(context.mRemoteComposeState.getFromId(106)).isSameInstanceAs(overrideData)

    // While overridden, document loads are blocked.
    context.loadText(100, "Blocked")
    context.loadFloat(101, 0.5f)
    context.loadInteger(102, 1)
    context.loadInteger(103, 0)
    assertThat(context.getText(100)).isEqualTo("Overridden")
    assertThat(context.getFloat(101)).isEqualTo(4.25f)
    assertThat(context.getInteger(102)).isEqualTo(99)
    assertThat(context.getInteger(103)).isEqualTo(1)

    // Negative controls: clearing restores latest loaded value and unlocks future loads.
    context.clearNamedStringOverride("title")
    context.clearNamedFloatOverride("ratio")
    context.clearNamedIntegerOverride("count")
    context.clearNamedBooleanOverride("enabled")
    context.clearNamedDataOverride("blob")

    assertThat(context.getText(100)).isEqualTo("Blocked")
    assertThat(context.getFloat(101)).isEqualTo(0.5f)
    assertThat(context.getInteger(102)).isEqualTo(1)
    assertThat(context.getInteger(103)).isEqualTo(0)

    context.loadText(100, "AfterClear")
    context.loadFloat(101, 7.5f)
    context.loadInteger(102, 12)
    context.loadInteger(103, 1)
    assertThat(context.getText(100)).isEqualTo("AfterClear")
    assertThat(context.getFloat(101)).isEqualTo(7.5f)
    assertThat(context.getInteger(102)).isEqualTo(12)
    assertThat(context.getInteger(103)).isEqualTo(1)
  }

  @Test
  fun namedOverrides_appliedBeforeLoadVariableName_pendingAppliedAndClearedCleanly() {
    val context = ReferenceHeadlessRemoteContext()
    val pendingData = listOf("pending")

    context.setNamedStringOverride("title", "PendingTitle")
    context.setNamedFloatOverride("ratio", 2.75f)
    context.setNamedIntegerOverride("count", 77)
    context.setNamedBooleanOverride("enabled", true)
    context.setNamedColorOverride("accent", 0xFF123456.toInt())
    context.setNamedLong("timestamp", 123_456_789_012L)
    context.setNamedDataOverride("blob", pendingData)

    // Negative control: pending override cleared before registration must never apply.
    context.setNamedFloatOverride("canceled", 88.0f)
    context.clearNamedFloatOverride("canceled")

    registerBaseNamedVariables(context)
    context.loadFloat(107, 3.0f)
    context.loadVariableName("canceled", 107, NamedVariable.FLOAT_TYPE)

    assertThat(context.getText(100)).isEqualTo("PendingTitle")
    assertThat(context.getFloat(101)).isEqualTo(2.75f)
    assertThat(context.getInteger(102)).isEqualTo(77)
    assertThat(context.getInteger(103)).isEqualTo(1)
    assertThat(context.getColor(104)).isEqualTo(0xFF123456.toInt())
    assertThat(context.getLong(105)).isEqualTo(123_456_789_012L)
    assertThat(context.mRemoteComposeState.getFromId(106)).isSameInstanceAs(pendingData)
    assertThat(context.getFloat(107)).isEqualTo(3.0f)
    assertThat(context.variableNameForId(101)).isEqualTo("ratio")
  }

  @Test
  fun hostHooksAndStorage_actionsClickAreasPathsDataMapsShadersBitmaps_recordedFaithfully() {
    val context = ReferenceHeadlessRemoteContext()
    context.loadText(200, "submitAction")
    context.loadText(201, "Submit button")
    context.loadText(202, "meta=primary")

    context.runAction(7, "clicked")
    context.runNamedAction(200, 42)
    context.hapticEffect(3)
    context.addClickArea(9, 201, 1f, 2f, 30f, 40f, 202)

    val path = floatArrayOf(0f, 0f, 10f, 20f)
    context.loadPathData(210, 1, path)
    val dataMap = DataMap(arrayOf("k"), byteArrayOf(0), intArrayOf(200))
    context.putDataMap(211, dataMap)
    val shader = ShaderData(212, 200, null, null, null)
    context.loadShader(212, shader)
    val expr = FloatExpression(213, floatArrayOf(1f, 2f, AnimatedFloatExpression.ADD), null)
    context.loadAnimatedFloat(213, expr)
    context.loadBitmap(214, 0, 1, 16, 8, byteArrayOf(1, 2, 3, 4))

    assertThat(context.recordedActions).containsExactly(RecordedHostAction(7, "clicked"))
    assertThat(context.recordedNamedActions)
      .containsExactly(RecordedNamedAction(200, "submitAction", 42))
    assertThat(context.recordedHapticEffects).containsExactly(3)
    assertThat(context.recordedClickAreas)
      .containsExactly(RecordedClickArea(9, "Submit button", 1f, 2f, 30f, 40f, "meta=primary"))
    assertThat(context.getPathData(210)).isEqualTo(path)
    assertThat(context.mRemoteComposeState.getPathWinding(210)).isEqualTo(1)
    assertThat(context.getDataMap(211)).isSameInstanceAs(dataMap)
    assertThat(context.getShader(212)).isSameInstanceAs(shader)
    assertThat(context.mRemoteComposeState.getFromId(213)).isSameInstanceAs(expr)
    assertThat(context.recordedBitmaps[214]).isEqualTo(RecordedBitmap(214, 0, 1, 16, 8, 4))

    // Negative controls after clearVariables / clearRecordedEvents.
    context.clearVariables()
    context.clearRecordedEvents()
    assertThat(context.namedVariables).isEmpty()
    assertThat(context.snapshotState()).isEmpty()
    assertThat(context.recordedClickAreas).isEmpty()
    assertThat(context.recordedBitmaps).isEmpty()
    assertThat(context.recordedActions).isEmpty()
    assertThat(context.recordedNamedActions).isEmpty()
    assertThat(context.recordedHapticEffects).isEmpty()
  }

  @Test
  fun formatStateTrace_localeAndEdgeCases_canonicalizesNegativeZeroHexAndEscapes() {
    val previousLocale = Locale.getDefault()
    try {
      Locale.setDefault(Locale.FRANCE)
      val trace =
        StateTraceFormatter.formatStateTrace(
          frame = 2,
          variables = mapOf(10 to -0.0f, 3 to 1.5f, 7 to 42),
          texts = mapOf(20 to "a\"b\\c\nd\te\u0007", 5 to "ok"),
          colors = mapOf(30 to 0x00ABCDEF, 12 to 0xFF010203.toInt()),
        )

      assertThat(trace)
        .isEqualTo(
          "frame 2 var:3=1.5 var:7=42 var:10=0.0 " +
            "text:5=\"ok\" text:20=\"a\\\"b\\\\c\\nd\\te\\u0007\" " +
            "color:12=#FF010203 color:30=#00ABCDEF",
        )
    } finally {
      Locale.setDefault(previousLocale)
    }

    // Negative control: negative frame index is rejected.
    assertFailsWith<IllegalArgumentException> {
      StateTraceFormatter.formatStateTrace(-1, emptyMap(), emptyMap(), emptyMap())
    }
  }

  @Test
  fun coreDocument_realInflationAndUpdateOps_producesDeterministicTraceWithNegativeControl() {
    val fixture = buildRealRemoteComposeFixture()

    fun runWith(
      epochMillis: Long,
      scaleOverride: Float? = null,
    ): Pair<String, ReferenceHeadlessRemoteContext> {
      val clock = FakeRemoteClock(initialEpochMillis = epochMillis)
      val doc = CoreDocument(clock)
      val buffer = RemoteComposeBuffer.fromInputStream(ByteArrayInputStream(fixture.bytes))
      doc.initFromBuffer(buffer)

      val context = ReferenceHeadlessRemoteContext(clock)
      doc.initializeContext(context)
      if (scaleOverride != null) {
        context.setNamedFloatOverride("scale", scaleOverride)
        doc.applyDataOperations(context)
      }
      context.updateOps()
      return context.formatStateTrace(frame = 0) to context
    }

    val baseMillis = FakeRemoteClock.DEFAULT_EPOCH_MILLIS + 15_000L
    val (trace1, ctx1) = runWith(baseMillis)
    val (trace2, _) = runWith(baseMillis)

    // Determinism across independent runs.
    assertThat(trace1).isEqualTo(trace2)
    // Computed expression: timeInSec (15.0) * scale (2.0) + 1.0 = 31.0
    assertThat(ctx1.getFloat(fixture.exprId)).isEqualTo(31.0f)
    assertThat(ctx1.getText(fixture.labelId)).isEqualTo("status:ok")
    assertThat(ctx1.getColor(fixture.accentId)).isEqualTo(0xFF112233.toInt())
    assertThat(trace1).contains("var:${fixture.exprId}=31.0")
    assertThat(trace1).contains("text:${fixture.labelId}=\"status:ok\"")
    assertThat(trace1).contains("color:${fixture.accentId}=#FF112233")
    assertThat(ctx1.snapshotState()[fixture.exprId]).isEqualTo(31.0f)

    // Negative control 1: overriding "scale" to 5.0 must diverge trace (15.0 * 5.0 + 1.0 = 76.0).
    val (traceOverridden, ctxOverridden) = runWith(baseMillis, scaleOverride = 5.0f)
    assertThat(traceOverridden).isNotEqualTo(trace1)
    assertThat(ctxOverridden.getFloat(fixture.exprId)).isEqualTo(76.0f)

    // Negative control 2: advancing deterministic clock by 10s must diverge trace (25 * 2 + 1 =
    // 51).
    val (traceLater, ctxLater) = runWith(baseMillis + 10_000L)
    assertThat(traceLater).isNotEqualTo(trace1)
    assertThat(ctxLater.getFloat(fixture.exprId)).isEqualTo(51.0f)
  }

  private fun registerBaseNamedVariables(context: ReferenceHeadlessRemoteContext) {
    context.loadText(100, "Initial")
    context.loadVariableName("title", 100, NamedVariable.STRING_TYPE)

    context.loadFloat(101, 1.5f)
    context.loadVariableName("ratio", 101, NamedVariable.FLOAT_TYPE)

    context.loadInteger(102, 10)
    context.loadVariableName("count", 102, NamedVariable.INT_TYPE)

    context.loadInteger(103, 0)
    context.loadVariableName("enabled", 103, NamedVariable.INT_TYPE)

    context.loadColor(104, 0xFFFF0000.toInt())
    context.loadVariableName("accent", 104, NamedVariable.COLOR_TYPE)

    context.putObject(105, LongConstant(105, 1_000L))
    context.loadVariableName("timestamp", 105, NamedVariable.LONG_TYPE)

    context.loadText(106, "baseData")
    context.loadVariableName("blob", 106, NamedVariable.STRING_TYPE)
  }

  private data class BuiltFixture(
    val bytes: ByteArray,
    val exprId: Int,
    val labelId: Int,
    val accentId: Int,
  )

  private fun buildRealRemoteComposeFixture(): BuiltFixture {
    var exprId = -1
    var labelId = -1
    var accentId = -1
    val creation =
      RemoteComposeContext(200, 100, "tier1-headless-test", RcPlatformServices.None) {
        val scaleNan = addNamedFloat("scale", 2.0f)
        val exprNan =
          floatExpression(
            RemoteContext.FLOAT_TIME_IN_SEC,
            scaleNan,
            AnimatedFloatExpression.MUL,
            1.0f,
            AnimatedFloatExpression.ADD,
          )
        exprId = Utils.idFromNan(exprNan)
        labelId = addNamedString("label", "status:ok")
        accentId = addNamedColor("accent", 0xFF112233.toInt())
      }
    val bytes = creation.buffer().copyOf(creation.bufferSize())
    return BuiltFixture(bytes = bytes, exprId = exprId, labelId = labelId, accentId = accentId)
  }

  private class CountingVariableSupport : VariableSupport {
    var dirtyCount: Int = 0
      private set

    override fun updateVariables(context: RemoteContext) {
      // No-op for dirty-notification tracking.
    }

    override fun registerListening(context: RemoteContext) {
      // Registration performed explicitly by test.
    }

    override fun markDirty() {
      dirtyCount++
    }
  }
}
