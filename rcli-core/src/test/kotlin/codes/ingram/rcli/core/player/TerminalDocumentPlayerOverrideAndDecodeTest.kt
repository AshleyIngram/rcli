package codes.ingram.rcli.core.player

import androidx.compose.remote.core.Limits
import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.RcProfiles
import androidx.compose.remote.core.WireBuffer
import androidx.compose.remote.core.operations.BitmapData
import androidx.compose.remote.core.operations.ColorConstant
import androidx.compose.remote.core.operations.ColorTheme
import androidx.compose.remote.core.operations.DrawRect
import androidx.compose.remote.core.operations.FloatConstant
import androidx.compose.remote.core.operations.Header
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.operations.ParticlesCompare
import androidx.compose.remote.core.operations.TextData
import androidx.compose.remote.core.operations.layout.ContainerEnd
import androidx.compose.remote.core.operations.loom.PatternDefine
import androidx.compose.remote.core.operations.loom.PatternInflation
import androidx.compose.remote.core.types.IntegerConstant
import androidx.compose.remote.core.types.LongConstant
import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class TerminalDocumentPlayerOverrideAndDecodeTest {
  @Test
  fun clearVariableOverride_livePlaybackAllTypes_restoresBaselinesAndActiveThemeOnRenderFrame() {
    val player = TerminalDocumentPlayer(RecordingProfile())
    player.setTheme(TerminalTheme.LIGHT)
    player.setViewport(TerminalMetrics(columns = 40, rows = 10))
    player.load(encodeAllTypedVariablesDocument())
    player.renderFrame()

    assertBaselineState(player.snapshotState(), expectedThemeColor = LIGHT_THEME_COLOR)
    assertThat(player.snapshotState()[55]).isEqualTo(SIBLING_ORIG_COLOR)

    // Double-override every type so clearing must restore the original baseline, not v1.
    player.setVariableOverride("vStr", "v1Str")
    player.setVariableOverride("vStr", "v2Str")
    player.setVariableOverride("vFloat", -10f)
    player.setVariableOverride("vFloat", -99f)
    player.setVariableOverride("vInt", -1)
    player.setVariableOverride("vInt", -42)
    player.setVariableOverride("vBool", false)
    player.setVariableOverride("vColor", GREEN)
    player.setVariableOverride("vColor", RED)
    player.setVariableOverride("vSiblingColor", BLUE)
    player.setVariableOverride("vLong", 111L)
    player.setVariableOverride("vLong", 999L)
    player.setVariableOverride("vImg", OVERRIDE_BITMAP_1)
    player.setVariableOverride("vImg", OVERRIDE_BITMAP_2)
    player.setVariableOverride("vThemeColor", RED)
    player.setVariableOverride("vNoDefault", 5.5f)
    // Switch theme while vThemeColor is overridden: override must hold until cleared.
    player.setTheme(TerminalTheme.DARK)
    player.renderFrame()

    val overridden = player.snapshotState()
    assertThat(overridden[50]).isEqualTo("v2Str")
    assertThat(overridden[51]).isEqualTo(-99f)
    assertThat(overridden[52]).isEqualTo(-42)
    assertThat(overridden[53]).isEqualTo(0)
    assertThat(overridden[54]).isEqualTo(RED.argb)
    assertThat(overridden[55]).isEqualTo(BLUE.argb)
    assertThat(overridden[56]).isEqualTo(999L)
    assertThat(overridden[57]).isEqualTo(OVERRIDE_BITMAP_2)
    assertThat(overridden[60]).isEqualTo(RED.argb)

    // Clear all overrides except sibling color vSiblingColor (negative control).
    for (name in ALL_CLEARED_NAMES + "vNoDefault") {
      player.clearVariableOverride(name)
    }
    player.renderFrame()

    val restored = player.snapshotState()
    assertBaselineState(restored, expectedThemeColor = DARK_THEME_COLOR)
    assertThat(restored[55]).isEqualTo(BLUE.argb)
  }

  @Test
  fun clearVariableOverride_preLoadOverridesAllTypes_restoresDocumentBaselinesOnRenderFrame() {
    val player = TerminalDocumentPlayer(RecordingProfile())
    player.setTheme(TerminalTheme.LIGHT)
    player.setViewport(TerminalMetrics(columns = 40, rows = 10))
    player.setVariableOverride("vStr", "preStr")
    player.setVariableOverride("vFloat", 777f)
    player.setVariableOverride("vInt", 888)
    player.setVariableOverride("vBool", false)
    player.setVariableOverride("vColor", RED)
    player.setVariableOverride("vLong", 555L)
    player.setVariableOverride("vImg", OVERRIDE_BITMAP_1)
    player.setVariableOverride("vThemeColor", RED)

    player.load(encodeAllTypedVariablesDocument())
    player.renderFrame()
    val preLoadState = player.snapshotState()
    assertThat(preLoadState[50]).isEqualTo("preStr")
    assertThat(preLoadState[51]).isEqualTo(777f)
    assertThat(preLoadState[57]).isEqualTo(OVERRIDE_BITMAP_1)
    assertThat(preLoadState[60]).isEqualTo(RED.argb)

    for (name in ALL_CLEARED_NAMES) {
      player.clearVariableOverride(name)
    }
    player.renderFrame()

    assertBaselineState(player.snapshotState(), expectedThemeColor = LIGHT_THEME_COLOR)
  }

  @Test
  fun clearVariableOverride_layoutDrivingWidthVariable_restoresOriginalBoxBoundsOnRenderFrame() {
    val clock = FakeTestClock(initialMillis = 2_000L)
    val player = TerminalDocumentPlayer(profile = RecordingProfile(), clock = clock)
    player.setViewport(
      TerminalMetrics(columns = 80, rows = 24, cellPixelWidth = 8f, cellPixelHeight = 16f),
    )
    player.load(encodeNamedWidthBoxDocument(varName = "boxWidth", initialWidth = 100f))

    assertThat(player.renderFrame().needsRepaint).isFalse()
    assertThat(player.dumpLayoutTree())
      .contains("  LAYOUT id=2 type=BoxLayout x=0.0 y=0.0 w=100.0 h=40.0 vis=VISIBLE")

    // Override layout-driving float variable and settle to 250.0.
    player.setVariableOverride("boxWidth", 250f)
    clock.advanceBy(16L)
    assertThat(player.renderFrame().needsRepaint).isTrue()
    clock.advanceBy(16L)
    assertThat(player.renderFrame().needsRepaint).isTrue()
    clock.advanceBy(1_000L)
    player.renderFrame()
    assertThat(player.dumpLayoutTree())
      .contains("  LAYOUT id=2 type=BoxLayout x=0.0 y=0.0 w=250.0 h=40.0 vis=VISIBLE")

    // Clear override: live playback restores baseline 100f and transitions layout back to w=100.0.
    player.clearVariableOverride("boxWidth")
    assertThat(player.snapshotState()[44]).isEqualTo(100f)
    clock.advanceBy(16L)
    val restoreTrigger = player.renderFrame()
    assertThat(restoreTrigger.needsRepaint).isTrue()
    assertThat(restoreTrigger.nextWakeDelayMs).isEqualTo(0L)
    clock.advanceBy(16L)
    assertThat(player.renderFrame().needsRepaint).isTrue()

    clock.advanceBy(1_000L)
    player.renderFrame()
    assertThat(player.dumpLayoutTree())
      .contains("  LAYOUT id=2 type=BoxLayout x=0.0 y=0.0 w=100.0 h=40.0 vis=VISIBLE")
    clock.advanceBy(16L)
    val settled = player.renderFrame()
    assertThat(settled.needsRepaint).isFalse()
    assertThat(settled.nextWakeDelayMs).isNull()
  }

  @Test
  fun load_malformedOomBombAndMissingTextIdInitFailure_throwsIllegalArgumentAndPreservesState() {
    val player = TerminalDocumentPlayer(RecordingProfile())
    val validBytes = encodeDocument { wb ->
      writeV8Header(wb, width = 160, height = 80)
      FloatConstant.apply(wb, 42, 7.5f)
      DrawRect.apply(wb, 0f, 0f, 16f, 16f)
    }

    player.setViewport(TerminalMetrics(columns = 20, rows = 5))
    player.load(validBytes)
    assertThat(player.snapshotState()[42]).isEqualTo(7.5f)
    assertThat(player.renderFrame().frame.grid[0, 0]).isEqualTo(Cell("R"))

    // 54-byte DATA_BITMAP_FONT stream claiming a 1.88 GB UTF-8 slice must fail with IAE, not OOM.
    val oomBomb = encodeDocument { wb ->
      writeV8Header(wb, width = 320, height = 240)
      wb.start(Operations.DATA_BITMAP_FONT)
      wb.writeInt(42)
      wb.writeInt(1)
      wb.writeInt(0x70000000)
    }
    assertFailsWith<IllegalArgumentException> { player.load(oomBomb) }

    // Same OOM-bomb payload inside a DEFLATE-compressed stream must also fail with IAE.
    val compressedOomBomb = Header.compressDocument(oomBomb, oomBomb.size)
    assertFailsWith<IllegalArgumentException> { player.load(compressedOomBomb) }

    // Negative length prefix in TextData must fail with IAE.
    val negativeLengthStream = encodeDocument { wb ->
      writeV8Header(wb, width = 320, height = 240)
      wb.start(Operations.DATA_TEXT)
      wb.writeInt(50)
      wb.writeInt(-1)
    }
    assertFailsWith<IllegalArgumentException> { player.load(negativeLengthStream) }

    // 58-byte TEXT_SUBTEXT referencing undefined text ID 99 throws NPE inside initializeContext;
    // load() must translate it into IllegalArgumentException without corrupting prior state.
    val missingTextIdStream = encodeDocument { wb ->
      writeV8Header(wb, width = 320, height = 240)
      wb.start(Operations.TEXT_SUBTEXT)
      wb.writeInt(42)
      wb.writeInt(99)
      wb.writeInt(0)
      wb.writeInt(1)
    }
    assertFailsWith<IllegalArgumentException> { player.load(missingTextIdStream) }

    // Prior valid document and rendered output must remain completely intact.
    assertThat(player.snapshotState()[42]).isEqualTo(7.5f)
    assertThat(player.renderFrame().frame.grid[0, 0]).isEqualTo(Cell("R"))
  }

  @Test
  fun load_malformedParticleCompareHugeSecondCount_throwsIllegalArgumentAndPreservesState() {
    val player = TerminalDocumentPlayer(RecordingProfile())
    val validBytes = encodeDocument { wb ->
      writeV8Header(wb, width = 160, height = 80)
      FloatConstant.apply(wb, 42, 7.5f)
      DrawRect.apply(wb, 0f, 0f, 16f, 16f)
    }

    player.setViewport(TerminalMetrics(columns = 20, rows = 5))
    player.load(validBytes)
    assertThat(player.snapshotState()[42]).isEqualTo(7.5f)
    assertThat(player.renderFrame().frame.grid[0, 0]).isEqualTo(Cell("R"))

    // Exact 68-byte PARTICLE_COMPARE (op 194) stream with second equation count 0x70000000
    // (0 bytes remaining) must fail with IAE instead of attempting a ~7.5 GB allocation.
    val rawBomb = encodeDocument { wb ->
      writeV8Header(wb, width = 320, height = 160)
      writeMalformedParticleCompare(wb, secondEquationCount = 0x70000000)
    }
    assertThat(rawBomb.size).isEqualTo(68)
    assertThat(assertFailsWith<IllegalArgumentException> { player.load(rawBomb) }.message)
      .contains("ParticlesCompare")

    // Exact same PARTICLE_COMPARE bomb inside a DEFLATE-compressed stream must also fail with IAE.
    val compressedBomb = Header.compressDocument(rawBomb, rawBomb.size)
    assertThat(assertFailsWith<IllegalArgumentException> { player.load(compressedBomb) }.message)
      .contains("ParticlesCompare")

    // Negative and over-limit second equation counts must also fail with IAE.
    val negativeCountStream = encodeDocument { wb ->
      writeV8Header(wb, width = 320, height = 160)
      writeMalformedParticleCompare(wb, secondEquationCount = -1)
    }
    assertThat(
        assertFailsWith<IllegalArgumentException> { player.load(negativeCountStream) }.message,
      )
      .contains("ParticlesCompare")

    val overLimit = Limits.MAX_PARTICLE_FLOAT_ARRAY_SIZE + 1
    val overLimitCountStream = encodeDocument { wb ->
      writeV8Header(wb, width = 320, height = 160)
      writeMalformedParticleCompare(wb, secondEquationCount = overLimit)
      repeat(overLimit) { wb.writeInt(0) }
    }
    assertThat(
        assertFailsWith<IllegalArgumentException> { player.load(overLimitCountStream) }.message,
      )
      .contains("ParticlesCompare")

    // Same PARTICLE_COMPARE bomb hidden inside a PatternDefine body + PatternInflation (under
    // PROFILE_ANDROIDX | PROFILE_EXPERIMENTAL where MACRO_DEFINE is registered) must also fail
    // with our ParticlesCompare bounds check rather than bypassing hardened decode during Loom
    // macro expansion.
    val patternBomb = encodeDocument { wb ->
      writeV8Header(
        wb,
        width = 320,
        height = 160,
        profiles = RcProfiles.PROFILE_ANDROIDX or RcProfiles.PROFILE_EXPERIMENTAL,
      )
      val sizePos = PatternDefine.apply(wb, 100, intArrayOf())
      writeMalformedParticleCompare(wb, secondEquationCount = 0x70000000)
      PatternDefine.applyEnd(wb, sizePos)
      ContainerEnd.apply(wb)
      PatternInflation.apply(wb, 100, intArrayOf())
    }
    assertThat(assertFailsWith<IllegalArgumentException> { player.load(patternBomb) }.message)
      .contains("ParticlesCompare")

    // Prior valid document and rendered output must remain completely intact.
    assertThat(player.snapshotState()[42]).isEqualTo(7.5f)
    assertThat(player.renderFrame().frame.grid[0, 0]).isEqualTo(Cell("R"))
  }

  private fun writeMalformedParticleCompare(wb: WireBuffer, secondEquationCount: Int) {
    wb.start(Operations.PARTICLE_COMPARE)
    wb.writeInt(50)
    wb.writeShort(0)
    wb.writeFloat(0f)
    wb.writeFloat(1f)
    wb.writeInt(0)
    wb.writeInt(0)
    wb.writeInt(secondEquationCount)
  }

  @Test
  fun load_validParticleCompareRawAndCompressed_decodesAndRetainsOperation() {
    val validBytes = encodeDocument { wb ->
      writeV8Header(wb, width = 320, height = 160)
      ParticlesCompare.apply(
        wb,
        50,
        0.toShort(),
        0f,
        10f,
        floatArrayOf(1f, 2f),
        arrayOf(floatArrayOf(3f), floatArrayOf(4f, 5f)),
        arrayOf(floatArrayOf(6f), floatArrayOf(7f, 8f, 9f)),
        intArrayOf(1, 2),
        intArrayOf(1, 3),
      )
      ContainerEnd.apply(wb)
      FloatConstant.apply(wb, 43, 9.25f)
    }

    val rawPlayer = TerminalDocumentPlayer(RecordingProfile())
    rawPlayer.load(validBytes)
    assertThat(rawPlayer.activeDocument!!.operations.filterIsInstance<ParticlesCompare>())
      .hasSize(1)
    assertThat(rawPlayer.snapshotState()[43]).isEqualTo(9.25f)

    val compressedBytes = Header.compressDocument(validBytes, validBytes.size)
    val compressedPlayer = TerminalDocumentPlayer(RecordingProfile())
    compressedPlayer.load(compressedBytes)
    assertThat(compressedPlayer.activeDocument!!.operations.filterIsInstance<ParticlesCompare>())
      .hasSize(1)
    assertThat(compressedPlayer.snapshotState()[43]).isEqualTo(9.25f)

    // Negative control for PatternDefine wrapper: a valid Loom macro body containing
    // ParticlesCompare must decode cleanly under PROFILE_ANDROIDX | PROFILE_EXPERIMENTAL.
    val validPatternBytes = encodeDocument { wb ->
      writeV8Header(
        wb,
        width = 320,
        height = 160,
        profiles = RcProfiles.PROFILE_ANDROIDX or RcProfiles.PROFILE_EXPERIMENTAL,
      )
      val sizePos = PatternDefine.apply(wb, 100, intArrayOf())
      ParticlesCompare.apply(
        wb,
        50,
        0.toShort(),
        0f,
        10f,
        floatArrayOf(1f),
        arrayOf(floatArrayOf(2f)),
        arrayOf(floatArrayOf(3f)),
        intArrayOf(1),
        intArrayOf(1),
      )
      ContainerEnd.apply(wb)
      PatternDefine.applyEnd(wb, sizePos)
      ContainerEnd.apply(wb)
      PatternInflation.apply(wb, 100, intArrayOf())
      ContainerEnd.apply(wb)
      FloatConstant.apply(wb, 44, 11.5f)
    }
    val patternPlayer = TerminalDocumentPlayer(RecordingProfile())
    patternPlayer.load(validPatternBytes)
    assertThat(patternPlayer.activeDocument!!.operations.filterIsInstance<ParticlesCompare>())
      .hasSize(1)
    assertThat(patternPlayer.snapshotState()[44]).isEqualTo(11.5f)
  }

  private fun assertBaselineState(state: Map<Int, Any?>, expectedThemeColor: Int) {
    assertThat(state[50]).isEqualTo("origStr")
    assertThat(state[51]).isEqualTo(12.5f)
    assertThat(state[52]).isEqualTo(77)
    assertThat(state[53]).isEqualTo(1)
    assertThat(state[54]).isEqualTo(ORIG_COLOR)
    assertThat(state[56]).isEqualTo(ORIG_LONG)
    assertThat(state[57]).isEqualTo(ORIG_BITMAP)
    assertThat(state[60]).isEqualTo(expectedThemeColor)
  }

  private fun encodeAllTypedVariablesDocument(): ByteArray = encodeDocument { wb ->
    writeV8Header(wb, width = 320, height = 240)
    NamedVariable.apply(wb, 50, NamedVariable.STRING_TYPE, "vStr")
    TextData.apply(wb, 50, "origStr")
    NamedVariable.apply(wb, 51, NamedVariable.FLOAT_TYPE, "vFloat")
    FloatConstant.apply(wb, 51, 12.5f)
    NamedVariable.apply(wb, 52, NamedVariable.INT_TYPE, "vInt")
    IntegerConstant.apply(wb, 52, 77)
    NamedVariable.apply(wb, 53, NamedVariable.INT_TYPE, "vBool")
    IntegerConstant.apply(wb, 53, 1)
    NamedVariable.apply(wb, 54, NamedVariable.COLOR_TYPE, "vColor")
    ColorConstant.apply(wb, 54, ORIG_COLOR)
    NamedVariable.apply(wb, 55, NamedVariable.COLOR_TYPE, "vSiblingColor")
    ColorConstant.apply(wb, 55, SIBLING_ORIG_COLOR)
    NamedVariable.apply(wb, 56, NamedVariable.LONG_TYPE, "vLong")
    LongConstant.apply(wb, 56, ORIG_LONG)
    NamedVariable.apply(wb, 57, NamedVariable.IMAGE_TYPE, "vImg")
    BitmapData.apply(
      wb,
      57,
      BitmapData.TYPE_RAW8888,
      1.toShort(),
      BitmapData.ENCODING_INLINE,
      1.toShort(),
      byteArrayOf(0xFF.toByte(), 0x01, 0x02, 0x03),
    )
    TextData.apply(wb, 59, "surface")
    NamedVariable.apply(wb, 60, NamedVariable.COLOR_TYPE, "vThemeColor")
    ColorTheme.apply(wb, 60, 59, 0, 0, LIGHT_THEME_COLOR, DARK_THEME_COLOR)
    NamedVariable.apply(wb, 61, NamedVariable.FLOAT_TYPE, "vNoDefault")
  }

  private companion object {
    private const val LIGHT_THEME_COLOR: Int = 0xFFEEEEEE.toInt()
    private const val DARK_THEME_COLOR: Int = 0xFF111111.toInt()
    private const val ORIG_COLOR: Int = 0xFF112233.toInt()
    private const val SIBLING_ORIG_COLOR: Int = 0xFF445566.toInt()
    private const val ORIG_LONG: Long = 1_234_567_890_123L
    private val ORIG_BITMAP = DecodedBitmap(1, 1, intArrayOf(0xFF010203.toInt()))
    private val OVERRIDE_BITMAP_1 = DecodedBitmap(2, 2, intArrayOf(1, 2, 3, 4))
    private val OVERRIDE_BITMAP_2 = DecodedBitmap(1, 2, intArrayOf(5, 6))
    private val RED = TerminalColor.Rgb(0xFFFF0000.toInt())
    private val GREEN = TerminalColor.Rgb(0xFF00FF00.toInt())
    private val BLUE = TerminalColor.Rgb(0xFF0000FF.toInt())
    private val ALL_CLEARED_NAMES =
      listOf("vStr", "vFloat", "vInt", "vBool", "vColor", "vLong", "vImg", "vThemeColor")
  }
}
