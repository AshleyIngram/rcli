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
import androidx.compose.remote.core.operations.Theme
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
    assertThat(context.mRemoteComposeState.getFromId(106)).isEqualTo("baseData")

    context.loadText(100, "AfterClear")
    context.loadFloat(101, 7.5f)
    context.loadInteger(102, 12)
    context.loadInteger(103, 1)
    context.loadText(106, "AfterClearData")
    assertThat(context.getText(100)).isEqualTo("AfterClear")
    assertThat(context.getFloat(101)).isEqualTo(7.5f)
    assertThat(context.getInteger(102)).isEqualTo(12)
    assertThat(context.getInteger(103)).isEqualTo(1)
    assertThat(context.getText(106)).isEqualTo("AfterClearData")

    // Clearing a named data override over a bitmap restores the RecordedBitmap.
    context.loadBitmap(108, 0, 1, 4, 4, byteArrayOf(1, 2))
    context.loadVariableName("avatar", 108, NamedVariable.IMAGE_TYPE)
    val altBlob = "alt-avatar"
    context.setNamedDataOverride("avatar", altBlob)
    assertThat(context.mRemoteComposeState.getFromId(108)).isEqualTo(altBlob)
    context.clearNamedDataOverride("avatar")
    assertThat(context.mRemoteComposeState.getFromId(108))
      .isEqualTo(RecordedBitmap(108, 0, 1, 4, 4, 2))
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
          variables =
            mapOf(
              10 to -0.0f,
              3 to 1.5f,
              7 to 42,
              11 to Float.NaN,
              12 to Utils.asNan(42),
              13 to Utils.asNan(99),
            ),
          texts = mapOf(20 to "a\"b\\c\nd\te\u0007", 5 to "ok"),
          colors = mapOf(30 to 0x00ABCDEF, 12 to 0xFF010203.toInt()),
        )

      assertThat(trace)
        .isEqualTo(
          "frame 2 var:3=1.5 var:7=42 var:10=0.0 var:11=NaN var:12=NaN(id=42) var:13=NaN(id=99) " +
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
      val nextUpdateMs = context.updateOps()
      assertThat(nextUpdateMs).isEqualTo(1_002)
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

  @Test
  fun namedOverrides_preRegisteredBeforeInitializeContext_surviveInitAndPaint() {
    val fixture = buildRealRemoteComposeFixture()
    val epochMillis = FakeRemoteClock.DEFAULT_EPOCH_MILLIS + 15_000L

    val clock = FakeRemoteClock(initialEpochMillis = epochMillis)
    val doc = CoreDocument(clock)
    doc.initFromBuffer(RemoteComposeBuffer.fromInputStream(ByteArrayInputStream(fixture.bytes)))
    val ctx = ReferenceHeadlessRemoteContext(clock)
    ctx.setPaintContext(TestNoOpPaintContext(ctx))

    ctx.setNamedFloatOverride("scale", 5.0f)
    ctx.setNamedStringOverride("label", "pre-init-label")
    ctx.setNamedColorOverride("accent", 0xFF00FF00.toInt())
    ctx.setNamedIntegerOverride("step", 99)
    ctx.setNamedBooleanOverride("enabled", false)
    ctx.setNamedLong("ts", 9_999L)
    // Negative control 1: canceled pending override must not take effect.
    ctx.setNamedFloatOverride("canceled", 42.0f)
    ctx.clearNamedFloatOverride("canceled")

    doc.initializeContext(ctx)
    doc.paint(ctx, Theme.UNSPECIFIED)

    assertThat(ctx.getFloat(fixture.scaleId)).isEqualTo(5.0f)
    assertThat(ctx.getFloat(fixture.exprId)).isEqualTo(76.0f)
    assertThat(ctx.getText(fixture.labelId)).isEqualTo("pre-init-label")
    assertThat(ctx.getColor(fixture.accentId)).isEqualTo(0xFF00FF00.toInt())
    assertThat(ctx.getInteger(fixture.stepId)).isEqualTo(99)
    assertThat(ctx.getInteger(fixture.enabledId)).isEqualTo(0)
    assertThat(ctx.getLong(fixture.tsId)).isEqualTo(9_999L)
    assertThat(ctx.getLong(fixture.plainTsId)).isEqualTo(2_000L)
    assertThat(ctx.getFloat(fixture.canceledId)).isEqualTo(3.5f)

    // Negative control 2: clearPendingOverrides() wipes queued overrides before initializeContext.
    val clock2 = FakeRemoteClock(initialEpochMillis = epochMillis)
    val doc2 = CoreDocument(clock2)
    doc2.initFromBuffer(RemoteComposeBuffer.fromInputStream(ByteArrayInputStream(fixture.bytes)))
    val ctx2 = ReferenceHeadlessRemoteContext(clock2)
    ctx2.setPaintContext(TestNoOpPaintContext(ctx2))
    ctx2.setNamedFloatOverride("scale", 9.0f)
    ctx2.setNamedLong("ts", 8_888L)
    ctx2.clearPendingOverrides()

    doc2.initializeContext(ctx2)
    doc2.paint(ctx2, Theme.UNSPECIFIED)

    assertThat(ctx2.getFloat(fixture.scaleId)).isEqualTo(2.0f)
    assertThat(ctx2.getFloat(fixture.exprId)).isEqualTo(31.0f)
    assertThat(ctx2.getInteger(fixture.enabledId)).isEqualTo(1)
    assertThat(ctx2.getLong(fixture.tsId)).isEqualTo(1_000L)
  }

  @Test
  fun clearVariables_standaloneReset_wipesStateOverridesAndListenersPreservingPending() {
    val context = ReferenceHeadlessRemoteContext()
    val staleListener = CountingVariableSupport()
    context.listensTo(42, staleListener)
    context.overrideFloat(42, 99.0f)
    context.overrideInteger(43, 999)
    context.loadText(44, "overrideOld")
    context.overrideText(44, 44)
    context.loadVariableName("accent", 45, NamedVariable.COLOR_TYPE)
    context.setNamedColorOverride("accent", 0xFFFF0000.toInt())
    context.setNamedFloatOverride("queuedScale", 7.25f)
    val dirtyBeforeClear = staleListener.dirtyCount

    context.clearVariables()

    // Stale overrides and values are wiped so fresh loads apply normally.
    context.loadFloat(42, 2.5f)
    context.loadInteger(43, 20)
    context.loadText(44, "fresh")
    context.loadColor(45, 0xFF00FF00.toInt())
    assertThat(context.getFloat(42)).isEqualTo(2.5f)
    assertThat(context.getInteger(43)).isEqualTo(20)
    assertThat(context.getText(44)).isEqualTo("fresh")
    assertThat(context.getColor(45)).isEqualTo(0xFF00FF00.toInt())
    assertThat(staleListener.dirtyCount).isEqualTo(dirtyBeforeClear)

    // Pending overrides survive clearVariables and bind on loadVariableName.
    context.loadVariableName("queuedScale", 70, NamedVariable.FLOAT_TYPE)
    context.loadFloat(70, 1.0f)
    assertThat(context.getFloat(70)).isEqualTo(7.25f)

    // Negative control: explicit clearPendingOverrides prevents subsequent binding.
    context.setNamedFloatOverride("droppedScale", 8.5f)
    context.clearPendingOverrides()
    context.loadVariableName("droppedScale", 71, NamedVariable.FLOAT_TYPE)
    context.loadFloat(71, 1.25f)
    assertThat(context.getFloat(71)).isEqualTo(1.25f)
  }

  @Test
  fun clearVariables_reusedAcrossDocumentsAndStandalone_doesNotCorruptPriorDocumentState() {
    val epochMillis = FakeRemoteClock.DEFAULT_EPOCH_MILLIS + 15_000L
    val clock = FakeRemoteClock(initialEpochMillis = epochMillis)
    val fixture1 = buildRealRemoteComposeFixture(scale = 2.0f, label = "doc1-label")
    val fixture2 = buildRealRemoteComposeFixture(scale = 7.0f, label = "doc2-label")

    val doc1 = CoreDocument(clock)
    doc1.initFromBuffer(RemoteComposeBuffer.fromInputStream(ByteArrayInputStream(fixture1.bytes)))
    val doc2 = CoreDocument(clock)
    doc2.initFromBuffer(RemoteComposeBuffer.fromInputStream(ByteArrayInputStream(fixture2.bytes)))

    val sharedCtx = ReferenceHeadlessRemoteContext(clock)
    sharedCtx.setPaintContext(TestNoOpPaintContext(sharedCtx))

    doc1.initializeContext(sharedCtx)
    doc1.paint(sharedCtx, Theme.UNSPECIFIED)
    assertThat(sharedCtx.getFloat(fixture1.scaleId)).isEqualTo(2.0f)
    assertThat(sharedCtx.getFloat(fixture1.exprId)).isEqualTo(31.0f)
    assertThat(sharedCtx.getText(fixture1.labelId)).isEqualTo("doc1-label")

    // Reusing sharedCtx for doc2 triggers clearVariables() and must not wipe doc1's state.
    doc2.initializeContext(sharedCtx)
    doc2.paint(sharedCtx, Theme.UNSPECIFIED)
    assertThat(sharedCtx.getFloat(fixture2.scaleId)).isEqualTo(7.0f)
    assertThat(sharedCtx.getFloat(fixture2.exprId)).isEqualTo(106.0f)
    assertThat(sharedCtx.getText(fixture2.labelId)).isEqualTo("doc2-label")

    assertThat(doc1.remoteComposeState.getFloat(fixture1.scaleId)).isEqualTo(2.0f)
    assertThat(doc1.remoteComposeState.getFromId(fixture1.labelId)).isEqualTo("doc1-label")
    val freshCtx1 = ReferenceHeadlessRemoteContext(clock)
    freshCtx1.setPaintContext(TestNoOpPaintContext(freshCtx1))
    doc1.paint(freshCtx1, Theme.UNSPECIFIED)
    assertThat(freshCtx1.getFloat(fixture1.scaleId)).isEqualTo(2.0f)
    assertThat(freshCtx1.getFloat(fixture1.exprId)).isEqualTo(31.0f)
    assertThat(freshCtx1.getText(fixture1.labelId)).isEqualTo("doc1-label")

    // Standalone clearVariables() detaches sharedCtx cleanly without wiping doc2's state.
    sharedCtx.clearVariables()
    assertThat(sharedCtx.mRemoteComposeState).isNotSameInstanceAs(doc2.remoteComposeState)
    assertThat(sharedCtx.snapshotState()).isEmpty()
    assertThat(sharedCtx.getText(fixture2.labelId)).isNull()

    // Negative control: subsequent writes to cleared sharedCtx do not leak into doc2.
    sharedCtx.loadFloat(fixture2.scaleId, 99.0f)
    sharedCtx.loadText(fixture2.labelId, "isolated-write")
    assertThat(sharedCtx.getFloat(fixture2.scaleId)).isEqualTo(99.0f)
    assertThat(doc2.remoteComposeState.getFloat(fixture2.scaleId)).isEqualTo(7.0f)
    assertThat(doc2.remoteComposeState.getFromId(fixture2.labelId)).isEqualTo("doc2-label")

    val freshCtx2 = ReferenceHeadlessRemoteContext(clock)
    freshCtx2.setPaintContext(TestNoOpPaintContext(freshCtx2))
    doc2.paint(freshCtx2, Theme.UNSPECIFIED)
    assertThat(freshCtx2.getFloat(fixture2.scaleId)).isEqualTo(7.0f)
    assertThat(freshCtx2.getFloat(fixture2.exprId)).isEqualTo(106.0f)
    assertThat(freshCtx2.getText(fixture2.labelId)).isEqualTo("doc2-label")
  }

  @Test
  fun setNamedLong_longConstantApplyAndApplyDataOps_retainsOverriddenValue() {
    val fixture = buildRealRemoteComposeFixture()
    val clock = FakeRemoteClock(initialEpochMillis = FakeRemoteClock.DEFAULT_EPOCH_MILLIS)
    val doc = CoreDocument(clock)
    doc.initFromBuffer(RemoteComposeBuffer.fromInputStream(ByteArrayInputStream(fixture.bytes)))
    val ctx = ReferenceHeadlessRemoteContext(clock)
    ctx.setPaintContext(TestNoOpPaintContext(ctx))

    doc.initializeContext(ctx)
    assertThat(ctx.getLong(fixture.tsId)).isEqualTo(1_000L)
    assertThat(ctx.getLong(fixture.plainTsId)).isEqualTo(2_000L)

    ctx.setNamedLong("ts", 9_876_543_210L)
    doc.applyDataOperations(ctx)
    doc.paint(ctx, Theme.UNSPECIFIED)

    assertThat(ctx.getLong(fixture.tsId)).isEqualTo(9_876_543_210L)
    // Negative control: un-overridden LongConstant updates freely via putObject.
    assertThat(ctx.getLong(fixture.plainTsId)).isEqualTo(2_000L)
    ctx.putObject(fixture.plainTsId, LongConstant(fixture.plainTsId, 4_567L))
    assertThat(ctx.getLong(fixture.plainTsId)).isEqualTo(4_567L)
  }

  @Test
  fun zeroAndSameValueOverrides_booleanFalseZeroAndSelfText_stayLockedAndRestoreOnClear() {
    val context = ReferenceHeadlessRemoteContext()
    context.loadVariableName("enabled", 103, NamedVariable.INT_TYPE)
    context.loadVariableName("zeroF", 101, NamedVariable.FLOAT_TYPE)
    context.loadVariableName("zeroI", 102, NamedVariable.INT_TYPE)
    context.setNamedBooleanOverride("enabled", false)
    context.setNamedFloatOverride("zeroF", 0.0f)
    context.setNamedIntegerOverride("zeroI", 0)

    // Subsequent non-zero loads must be blocked despite matching unset 0/0.0f defaults.
    context.loadInteger(103, 1)
    context.loadFloat(101, 5.5f)
    context.loadInteger(102, 42)
    assertThat(context.getInteger(103)).isEqualTo(0)
    assertThat(context.getFloat(101)).isEqualTo(0.0f)
    assertThat(context.getInteger(102)).isEqualTo(0)

    // Same-value direct overrides (including self overrideText) must also lock.
    context.loadFloat(110, 2.5f)
    context.overrideFloat(110, 2.5f)
    context.loadFloat(110, 99.0f)
    assertThat(context.getFloat(110)).isEqualTo(2.5f)

    context.loadInteger(111, 7)
    context.overrideInteger(111, 7)
    context.loadInteger(111, 88)
    assertThat(context.getInteger(111)).isEqualTo(7)

    context.loadText(112, "same")
    context.overrideText(112, 112)
    context.loadText(112, "mutated")
    assertThat(context.getText(112)).isEqualTo("same")

    // Negative control: clearing restores the latest loaded document values and unlocks updates.
    context.clearNamedBooleanOverride("enabled")
    context.clearNamedFloatOverride("zeroF")
    context.clearNamedIntegerOverride("zeroI")
    assertThat(context.getInteger(103)).isEqualTo(1)
    assertThat(context.getFloat(101)).isEqualTo(5.5f)
    assertThat(context.getInteger(102)).isEqualTo(42)

    context.loadFloat(101, 8.25f)
    assertThat(context.getFloat(101)).isEqualTo(8.25f)
  }

  @Test
  fun outOfBoundsIds_negativeAndLargeIds_avoidCrashesPhantomTracesAndNotifyListeners() {
    val context = ReferenceHeadlessRemoteContext()
    context.loadText(50, "source")

    for (invalidId in intArrayOf(-1, Int.MIN_VALUE)) {
      context.loadFloat(invalidId, 5.0f)
      context.loadText(invalidId, "bad")
      context.loadInteger(invalidId, 7)
      context.loadColor(invalidId, 0xFF0000FF.toInt())
      context.putObject(invalidId, LongConstant(invalidId, 99L))
      context.loadBitmap(invalidId, 0, 1, 2, 2, byteArrayOf(1))
      context.overrideFloat(invalidId, 1.0f)
      context.overrideInteger(invalidId, 2)
      context.overrideText(invalidId, 50)
    }

    // Table-backed OOB IDs (>= 10_000) must not emit phantom 0 / 0.0 entries.
    context.loadInteger(10_000, 777)
    context.loadInteger(16_384, 888)
    context.overrideFloat(10_001, 9.5f)
    context.overrideInteger(10_002, 77)
    context.overrideText(10_003, 50)
    context.loadVariableName("bigFloat", 10_004, NamedVariable.FLOAT_TYPE)
    context.setNamedFloatOverride("bigFloat", 4.5f)

    assertThat(context.snapshotState().keys).containsExactly(50)
    assertThat(context.formatStateTrace(0)).isEqualTo("frame 0 text:50=\"source\"")

    // High IDs (>= 10_000) for loadFloat / loadText round-trip and notify listeners on change.
    val floatListener = CountingVariableSupport()
    val textListener = CountingVariableSupport()
    context.listensTo(16_384, floatListener)
    context.listensTo(16_385, textListener)

    context.loadFloat(16_384, 3.25f)
    context.loadText(16_385, "localText")
    assertThat(context.getFloat(16_384)).isEqualTo(3.25f)
    assertThat(context.getText(16_385)).isEqualTo("localText")
    assertThat(floatListener.dirtyCount).isEqualTo(1)
    assertThat(textListener.dirtyCount).isEqualTo(1)

    // Negative control: reloading identical values does not spuriously notify; new value does.
    context.loadFloat(16_384, 3.25f)
    context.loadText(16_385, "localText")
    assertThat(floatListener.dirtyCount).isEqualTo(1)
    assertThat(textListener.dirtyCount).isEqualTo(1)

    context.loadFloat(16_384, 6.5f)
    context.loadText(16_385, "updatedLocal")
    assertThat(floatListener.dirtyCount).isEqualTo(2)
    assertThat(textListener.dirtyCount).isEqualTo(2)
  }

  @Test
  fun negativeIds_intMapBackedWrites_ignoredWithoutThrowingOrAliasing() {
    val context = ReferenceHeadlessRemoteContext()
    context.loadText(50, "source")
    val ignoredListener = CountingVariableSupport()
    val ignoredPath = floatArrayOf(1f, 2f, 3f, 4f)
    val ignoredMap = DataMap(arrayOf("k"), byteArrayOf(0), intArrayOf(50))
    val ignoredCollection = DataListFloat(0, floatArrayOf(9f, 8f))

    for (invalidId in intArrayOf(-1, Int.MIN_VALUE)) {
      context.loadPathData(invalidId, 1, ignoredPath)
      context.putDataMap(invalidId, ignoredMap)
      context.listensTo(invalidId, ignoredListener)
      context.addCollection(invalidId, ignoredCollection)
    }

    assertThat(context.getPathData(-1)).isNull()
    assertThat(context.getDataMap(-1)).isNull()
    assertThat(context.getListeners(-1)).isNull()
    // addCollection masks with 0xFFFFF; negative IDs must NOT alias to 0 or 0xFFFFF.
    val collections = checkNotNull(context.collectionsAccess)
    assertThat(collections.getFloats(0)).isNull()
    assertThat(collections.getFloats(0xFFFFF)).isNull()
    context.markVariableDirty(0)
    assertThat(ignoredListener.dirtyCount).isEqualTo(0)

    // Positive control: valid non-negative IDs store and notify normally.
    val validListener = CountingVariableSupport()
    val validPath = floatArrayOf(5f, 6f)
    val validMap = DataMap(arrayOf("ok"), byteArrayOf(0), intArrayOf(50))
    val validCollection = DataListFloat(63, floatArrayOf(1.25f, 2.5f))

    context.loadPathData(60, 2, validPath)
    context.putDataMap(61, validMap)
    context.listensTo(62, validListener)
    context.addCollection(63, validCollection)
    context.markVariableDirty(62)

    assertThat(context.getPathData(60)).isEqualTo(validPath)
    assertThat(context.mRemoteComposeState.getPathWinding(60)).isEqualTo(2)
    assertThat(context.getDataMap(61)).isSameInstanceAs(validMap)
    assertThat(context.getListeners(62)).containsExactly(validListener)
    assertThat(validListener.dirtyCount).isEqualTo(1)
    assertThat(collections.getFloats(63)).isEqualTo(floatArrayOf(1.25f, 2.5f))
  }

  @Test
  fun loadVariableName_reboundToNewId_removesStaleReverseMapping() {
    val context = ReferenceHeadlessRemoteContext()
    context.loadVariableName("metric", 200, NamedVariable.FLOAT_TYPE)
    context.loadVariableName("other", 201, NamedVariable.FLOAT_TYPE)
    assertThat(context.variableNameForId(200)).isEqualTo("metric")

    context.loadVariableName("metric", 202, NamedVariable.INT_TYPE)

    assertThat(context.variableNameForId(200)).isNull()
    assertThat(context.variableNameForId(202)).isEqualTo("metric")
    assertThat(context.namedVariables["metric"])
      .isEqualTo(NamedVariableEntry("metric", 202, NamedVariable.INT_TYPE))
    // Negative control: unrelated variable binding stays intact.
    assertThat(context.variableNameForId(201)).isEqualTo("other")

    // Re-binding the same name to the same ID preserves its reverse mapping.
    context.loadVariableName("metric", 202, NamedVariable.FLOAT_TYPE)
    assertThat(context.variableNameForId(202)).isEqualTo("metric")

    // Same ID rebound to a new name evicts prior name and preserves bijection on later rebind.
    context.loadFloat(10, 1.5f)
    context.loadFloat(20, 2.5f)
    context.loadVariableName("a", 10, NamedVariable.FLOAT_TYPE)
    context.loadVariableName("b", 10, NamedVariable.FLOAT_TYPE)
    assertThat(context.namedVariables).doesNotContainKey("a")
    assertThat(context.variableNameForId(10)).isEqualTo("b")

    // Negative control: overriding evicted "a" must not mutate ID 10 (queues pending instead).
    context.setNamedFloatOverride("a", 77.0f)
    assertThat(context.getFloat(10)).isEqualTo(1.5f)

    // Re-binding "a" to ID 20 must not wipe "b"'s reverse mapping for ID 10.
    context.loadVariableName("a", 20, NamedVariable.FLOAT_TYPE)
    assertThat(context.variableNameForId(10)).isEqualTo("b")
    assertThat(context.variableNameForId(20)).isEqualTo("a")
    assertThat(context.namedVariables["a"])
      .isEqualTo(NamedVariableEntry("a", 20, NamedVariable.FLOAT_TYPE))
    assertThat(context.namedVariables["b"])
      .isEqualTo(NamedVariableEntry("b", 10, NamedVariable.FLOAT_TYPE))
    assertThat(context.getFloat(10)).isEqualTo(1.5f)
    assertThat(context.getFloat(20)).isEqualTo(77.0f)
  }

  @Test
  fun updateOps_idleContinuousAndTimeInSecListeners_returnsExpectedDelays() {
    val clock = FakeRemoteClock(initialEpochMillis = FakeRemoteClock.DEFAULT_EPOCH_MILLIS + 250L)
    val context = ReferenceHeadlessRemoteContext(clock)

    // Idle negative control: no listeners -> -1.
    assertThat(context.updateOps()).isEqualTo(-1)

    // ID_TIME_IN_SEC at +250ms -> deterministic delay until next second boundary (752 ms).
    context.listensTo(RemoteContext.ID_TIME_IN_SEC, CountingVariableSupport())
    assertThat(context.updateOps()).isEqualTo(752)

    // ID_CONTINUOUS_SEC takes precedence -> 1 ms (next frame).
    context.listensTo(RemoteContext.ID_CONTINUOUS_SEC, CountingVariableSupport())
    assertThat(context.updateOps()).isEqualTo(1)
  }

  @Test
  fun getLong_longConstantIntegerAndMissingIds_returnsExpectedFallbacks() {
    val context = ReferenceHeadlessRemoteContext()
    context.putObject(300, LongConstant(300, 9_000_000_000L))
    context.loadInteger(301, 42)

    assertThat(context.getLong(300)).isEqualTo(9_000_000_000L)
    assertThat(context.getLong(301)).isEqualTo(42L)
    // Negative control: absent ID returns 0L.
    assertThat(context.getLong(302)).isEqualTo(0L)
  }

  @Test
  fun namedOverrides_sameNameMultiTypeAndMismatchedTypes_routesOnlyMatchingEntries() {
    val context = ReferenceHeadlessRemoteContext()
    context.loadFloat(42, 12.0f)
    context.loadVariableName("shared", 42, NamedVariable.FLOAT_TYPE)
    context.loadText(43, "base_shared")
    context.loadVariableName("shared", 43, NamedVariable.STRING_TYPE)

    // Matching overrides route to their respective typed IDs without cross-polluting.
    context.setNamedFloatOverride("shared", 10.0f)
    context.setNamedStringOverride("shared", "hello")
    assertThat(context.getFloat(42)).isEqualTo(10.0f)
    assertThat(context.getText(43)).isEqualTo("hello")
    assertThat(context.formatStateTrace(0)).isEqualTo("frame 0 var:42=10.0 text:43=\"hello\"")

    // Negative control: mismatched-type override on float-only variable leaves state untouched.
    context.loadFloat(44, 5.0f)
    context.loadVariableName("onlyFloat", 44, NamedVariable.FLOAT_TYPE)
    context.setNamedStringOverride("onlyFloat", "wrong")
    context.setNamedIntegerOverride("onlyFloat", 99)
    assertThat(context.getFloat(44)).isEqualTo(5.0f)
    assertThat(context.getText(44)).isNull()
    assertThat(context.formatStateTrace(0))
      .isEqualTo("frame 0 var:42=10.0 var:44=5.0 text:43=\"hello\"")

    // Clearing each channel restores only its matching typed ID.
    context.clearNamedFloatOverride("shared")
    context.clearNamedStringOverride("shared")
    assertThat(context.getFloat(42)).isEqualTo(12.0f)
    assertThat(context.getText(43)).isEqualTo("base_shared")
  }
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

private class BuiltFixture(val bytes: ByteArray, private val ids: Map<String, Int>) {
  val scaleId: Int
    get() = ids.getValue("scale")

  val exprId: Int
    get() = ids.getValue("expr")

  val labelId: Int
    get() = ids.getValue("label")

  val accentId: Int
    get() = ids.getValue("accent")

  val stepId: Int
    get() = ids.getValue("step")

  val enabledId: Int
    get() = ids.getValue("enabled")

  val tsId: Int
    get() = ids.getValue("ts")

  val plainTsId: Int
    get() = ids.getValue("plainTs")

  val canceledId: Int
    get() = ids.getValue("canceled")
}

private fun buildRealRemoteComposeFixture(
  scale: Float = 2.0f,
  label: String = "status:ok",
): BuiltFixture {
  val ids = LinkedHashMap<String, Int>()
  val creation =
    RemoteComposeContext(200, 100, "tier1-headless-test", RcPlatformServices.None) {
      val scaleNan = addNamedFloat("scale", scale)
      ids["scale"] = Utils.idFromNan(scaleNan)
      val exprNan =
        floatExpression(
          RemoteContext.FLOAT_TIME_IN_SEC,
          scaleNan,
          AnimatedFloatExpression.MUL,
          1.0f,
          AnimatedFloatExpression.ADD,
        )
      ids["expr"] = Utils.idFromNan(exprNan)
      ids["label"] = addNamedString("label", label)
      ids["accent"] = addNamedColor("accent", 0xFF112233.toInt())
      ids["step"] = addNamedInt("step", 10).toInt()
      ids["enabled"] = addNamedInt("enabled", 1).toInt()
      ids["ts"] = addNamedLong("ts", 1_000L)
      ids["plainTs"] = addNamedLong("plainTs", 2_000L)
      ids["canceled"] = Utils.idFromNan(addNamedFloat("canceled", 3.5f))
    }
  val bytes = creation.buffer().copyOf(creation.bufferSize())
  return BuiltFixture(bytes = bytes, ids = ids)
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
