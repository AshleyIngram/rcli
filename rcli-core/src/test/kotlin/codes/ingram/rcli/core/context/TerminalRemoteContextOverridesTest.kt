package codes.ingram.rcli.core.context

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.RemoteClock
import androidx.compose.remote.core.RemoteComposeBuffer
import androidx.compose.remote.core.operations.BitmapData
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.types.LongConstant
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import org.junit.jupiter.api.Test

class TerminalRemoteContextOverridesTest {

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

    // clearNamedStringOverride preserves surviving DATA override live AND across reload (S1/S2/S3)
    for (scenario in 0..2) {
      val ctx = TerminalRemoteContext()
      ctx.loadText(70, "doc")
      ctx.loadVariableName("s", 70, NamedVariable.STRING_TYPE)
      if (scenario == 1) ctx.setNamedStringOverride("s", "str1")
      ctx.setNamedDataOverride("s", "data2")
      if (scenario == 2) ctx.setNamedStringOverride("s", "str1")

      ctx.clearNamedStringOverride("s")
      ctx.loadText(70, "doc-after-clear")
      assertThat(ctx.getText(70)).isEqualTo("data2")

      ctx.clearVariables()
      ctx.mRemoteComposeState.reset()
      ctx.loadText(70, "doc-reload")
      ctx.loadVariableName("s", 70, NamedVariable.STRING_TYPE)
      assertThat(ctx.getText(70)).isEqualTo("data2")
    }
  }

  @Test
  fun getBitmap_clearedOverwrittenResetOrDirectOverride_returnsNullWithoutStaleLeak() {
    val context = TerminalRemoteContext()
    val pixel = byteArrayOf(0xFF.toByte())

    // 1. While overridden with non-bitmap data getBitmap returns null; clearing restores baseline
    // bitmap (or remains null when no baseline bitmap existed).
    context.loadBitmap(62, BitmapData.ENCODING_INLINE, BitmapData.TYPE_RAW8, 1, 1, pixel)
    context.loadVariableName("imgC", 62, NamedVariable.IMAGE_TYPE)
    context.setNamedDataOverride("imgC", "non-bitmap")
    assertThat(context.getBitmap(62)).isNull()
    context.clearNamedDataOverride("imgC")
    assertThat(context.getBitmap(62)).isEqualTo(DecodedBitmap(1, 1, intArrayOf(0xFFFFFFFF.toInt())))

    context.loadVariableName("imgNoBase", 68, NamedVariable.IMAGE_TYPE)
    context.setNamedDataOverride("imgNoBase", "non-bitmap")
    context.clearNamedDataOverride("imgNoBase")
    assertThat(context.getBitmap(68)).isNull()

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

    // 5. Direct mRemoteComposeState.overrideData(bitmap) + blocked loadText keeps bitmap in
    // snapshot
    val directBitmap = DecodedBitmap(1, 1, intArrayOf(0xFF224466.toInt()))
    context.loadBitmap(66, BitmapData.ENCODING_INLINE, BitmapData.TYPE_RAW8, 1, 1, pixel)
    context.mRemoteComposeState.overrideData(66, directBitmap)
    context.loadText(66, "blocked")
    assertThat(context.snapshotState()[66]).isEqualTo(directBitmap)
    assertThat(context.getBitmap(66)).isEqualTo(directBitmap)

    context.mRemoteComposeState.overrideData(67, directBitmap)
    context.loadText(67, "blocked")
    assertThat(context.snapshotState()).doesNotContainKey(67)
  }

  @Test
  fun overrideIntegerAndData_afterStandaloneStateReset_rearmsOverridesCleanly() {
    val context = TerminalRemoteContext()
    val pixel = byteArrayOf(0x7F)

    context.overrideInteger(50, 0)
    context.overrideFloat(52, 1.5f)
    context.loadBitmap(53, BitmapData.ENCODING_INLINE, BitmapData.TYPE_RAW8, 1, 1, pixel)
    context.loadVariableName("bm", 53, NamedVariable.IMAGE_TYPE)
    context.setNamedDataOverride("bm", "locked-bm")
    context.loadVariableName("epoch", 54, NamedVariable.LONG_TYPE)
    context.setNamedLong("epoch", 999L)
    context.loadFont(55, byteArrayOf(1, 2, 3))

    val sameRef = "same"
    context.loadText(51, sameRef)
    context.loadVariableName("sameKey", 51, NamedVariable.STRING_TYPE)
    context.setNamedStringOverride("sameKey", sameRef)

    // Standalone reset must clear stale caches immediately on first access
    context.mRemoteComposeState.reset()
    assertThat(context.snapshotState()).isEmpty()
    assertThat(context.getFontData(55)).isNull()

    // Re-arm integer 0 and same-ref string overrides after reset
    context.overrideInteger(50, 0)
    context.mRemoteComposeState.updateInteger(50, 99)
    assertThat(context.getInteger(50)).isEqualTo(0)

    context.loadText(51, sameRef)
    assertThat(context.getText(51)).isSameInstanceAs(sameRef)
    context.setNamedStringOverride("sameKey", sameRef)
    context.mRemoteComposeState.updateData(51, "changed")
    assertThat(context.getText(51)).isEqualTo("same")

    // Each load path must succeed as the very first call after reset() despite prior locks
    context.overrideFloat(52, 1.5f)
    context.mRemoteComposeState.reset()
    context.loadFloat(52, 8.5f)
    assertThat(context.getFloat(52)).isEqualTo(8.5f)

    context.overrideInteger(50, 7)
    context.mRemoteComposeState.reset()
    context.loadInteger(50, 42)
    assertThat(context.getInteger(50)).isEqualTo(42)

    context.setNamedStringOverride("sameKey", "locked")
    context.mRemoteComposeState.reset()
    context.loadText(51, "fresh-text")
    assertThat(context.getText(51)).isEqualTo("fresh-text")

    context.setNamedDataOverride("bm", "locked-bm")
    context.mRemoteComposeState.reset()
    context.loadBitmap(53, BitmapData.ENCODING_INLINE, BitmapData.TYPE_RAW8, 1, 1, pixel)
    assertThat(context.getBitmap(53)).isNotNull()

    context.setNamedLong("epoch", 999L)
    context.mRemoteComposeState.reset()
    LongConstant(54, 123L).apply(context)
    assertThat(context.getLong(54)).isEqualTo(123L)

    // setNamedLong as the very first call after reset must retain overriddenLongs entry
    context.mRemoteComposeState.reset()
    context.setNamedLong("epoch", 777L)
    LongConstant(54, 1L).apply(context)
    assertThat(context.getLong(54)).isEqualTo(777L)
  }
}
