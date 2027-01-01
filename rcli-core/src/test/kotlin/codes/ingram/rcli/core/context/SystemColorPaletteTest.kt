package codes.ingram.rcli.core.context

import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.WireBuffer
import androidx.compose.remote.core.operations.ColorConstant
import androidx.compose.remote.core.operations.ColorTheme
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.operations.TextData
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import codes.ingram.rcli.core.player.writeV8Header
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.ProfileCapabilities
import codes.ingram.rcli.core.profile.SupportLevel
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import com.google.common.truth.Truth.assertThat
import kotlin.test.Test

class SystemColorPaletteTest {
  private val stubProfile: TerminalProfile =
    object : TerminalProfile {
      override val id: String = "stub"
      override val capabilities: ProfileCapabilities = ProfileCapabilities(AnsiLevel.TRUECOLOR)

      override fun opcodeSupport(opcode: Int): SupportLevel = SupportLevel.SUPPORTED

      override fun createPaintContext(
        context: RemoteContext,
        metrics: TerminalMetrics,
        surface: TerminalSurfaceWriter,
      ): PaintContext = error("Unused in palette tests")
    }

  @Test
  fun resolveGroupColor_androidGroupValidIndices_returnsExpectedArgb() {
    val palette = SystemColorPalette.ANDROID_MATERIAL
    assertThat(palette.resolveGroupColor("android", 0)).isEqualTo(0xFF000000.toInt())
    assertThat(palette.resolveGroupColor("android", 1)).isEqualTo(0xFFFFFFFF.toInt())
    assertThat(palette.resolveGroupColor("android", 4)).isEqualTo(0xFF00DDFF.toInt())
    assertThat(palette.resolveGroupColor("android", 22)).isEqualTo(0xFF7F67BE.toInt())
    assertThat(palette.resolveGroupColor("android", 150)).isEqualTo(0xFFD0BCFF.toInt())
    assertThat(palette.resolveGroupColor("android", 153)).isEqualTo(0xFF6750A4.toInt())
    assertThat(palette.resolveGroupColor("android", 195)).isEqualTo(0xFF808080.toInt())
  }

  @Test
  fun resolveGroupColor_unknownGroupOrOutOfRangeIndex_returnsNull() {
    val palette = SystemColorPalette.ANDROID_MATERIAL
    assertThat(palette.resolveGroupColor("surface", 0)).isNull()
    assertThat(palette.resolveGroupColor(null, 0)).isNull()
    assertThat(palette.resolveGroupColor("android", (-1).toShort())).isNull()
    assertThat(palette.resolveGroupColor("android", 196.toShort())).isNull()
    assertThat(SystemColorPalette.NONE.resolveGroupColor("android", 4)).isNull()
  }

  @Test
  fun resolveNamedColor_androidColorPrefix_matchesGroupIndexValues() {
    val palette = SystemColorPalette.ANDROID_MATERIAL
    assertThat(palette.resolveNamedColor("color.holo_blue_bright"))
      .isEqualTo(palette.resolveGroupColor("android", 4))
    assertThat(palette.resolveNamedColor("color.system_accent1_500"))
      .isEqualTo(palette.resolveGroupColor("android", 22))
    assertThat(palette.resolveNamedColor("color.system_primary_dark"))
      .isEqualTo(palette.resolveGroupColor("android", 150))
    assertThat(palette.resolveNamedColor("color.tab_indicator_text"))
      .isEqualTo(palette.resolveGroupColor("android", 195))
  }

  @Test
  fun resolveNamedColor_unprefixedOrUnknownName_returnsNull() {
    val palette = SystemColorPalette.ANDROID_MATERIAL
    assertThat(palette.resolveNamedColor("holo_blue_bright")).isNull()
    assertThat(palette.resolveNamedColor("accent")).isNull()
    assertThat(palette.resolveNamedColor("")).isNull()
    assertThat(SystemColorPalette.NONE.resolveNamedColor("color.holo_blue_bright")).isNull()
  }

  @Test
  fun load_androidColorTheme_resolvesLightDarkAndUnspecifiedPaletteColors() {
    val bytes = encodeDocument { wb ->
      TextData.apply(wb, 10, "android")
      // Index 4 = HOLO_BLUE_BRIGHT (0xFF00DDFF), Index 12 = HOLO_RED_DARK (0xFFCC0000)
      ColorTheme.apply(
        wb,
        42,
        10,
        4.toShort(),
        12.toShort(),
        0xFFFFFFFF.toInt(),
        0xFFFFFFFF.toInt(),
      )
    }

    val player = TerminalDocumentPlayer(stubProfile)
    // Default theme is UNKNOWN -> Theme.UNSPECIFIED -> dark mode palette color loaded.
    player.load(bytes)
    assertThat(player.activeContext!!.getColor(42)).isEqualTo(0xFFCC0000.toInt())

    // Switching to LIGHT resolves light mode palette color; DARK switches back.
    player.setTheme(TerminalTheme.LIGHT)
    assertThat(player.activeContext!!.getColor(42)).isEqualTo(0xFF00DDFF.toInt())
    player.setTheme(TerminalTheme.DARK)
    assertThat(player.activeContext!!.getColor(42)).isEqualTo(0xFFCC0000.toInt())
  }

  @Test
  fun load_nonAndroidColorThemeAndPaletteNone_preserveDocumentFallbacks() {
    val customGroupDoc = encodeDocument { wb ->
      TextData.apply(wb, 10, "surface")
      ColorTheme.apply(
        wb,
        42,
        10,
        4.toShort(),
        12.toShort(),
        0xFF112233.toInt(),
        0xFF445566.toInt(),
      )
    }
    val androidGroupDoc = encodeDocument { wb ->
      TextData.apply(wb, 10, "android")
      ColorTheme.apply(
        wb,
        42,
        10,
        4.toShort(),
        12.toShort(),
        0xFF112233.toInt(),
        0xFF445566.toInt(),
      )
    }

    // Negative control 1: non-"android" group preserves fallbacks even with ANDROID_MATERIAL.
    val defaultPlayer = TerminalDocumentPlayer(stubProfile)
    defaultPlayer.setTheme(TerminalTheme.LIGHT)
    defaultPlayer.load(customGroupDoc)
    assertThat(defaultPlayer.activeContext!!.getColor(42)).isEqualTo(0xFF112233.toInt())

    // Negative control 2: SystemColorPalette.NONE preserves fallbacks on "android" group.
    val nonePlayer =
      TerminalDocumentPlayer(
        profile = stubProfile,
        systemColorPalette = SystemColorPalette.NONE,
      )
    nonePlayer.setTheme(TerminalTheme.LIGHT)
    nonePlayer.load(androidGroupDoc)
    assertThat(nonePlayer.activeContext!!.getColor(42)).isEqualTo(0xFF112233.toInt())
  }

  @Test
  fun load_namedAndroidColorVariable_usesPaletteAndExplicitOverridePrecedence() {
    val bytes = encodeDocument { wb ->
      NamedVariable.apply(wb, 50, NamedVariable.COLOR_TYPE, "color.holo_blue_bright")
      ColorConstant.apply(wb, 50, 0x00000000)
    }

    val player = TerminalDocumentPlayer(stubProfile)
    player.load(bytes)
    // Palette overrides the 0x00000000 placeholder COLOR_CONSTANT.
    assertThat(player.activeContext!!.getColor(50)).isEqualTo(0xFF00DDFF.toInt())

    // Explicit --color override takes precedence over palette; clearing restores palette.
    player.setVariableOverride(
      "color.holo_blue_bright",
      TerminalColor.Rgb(0xFFABCDEF.toInt()),
    )
    assertThat(player.activeContext!!.getColor(50)).isEqualTo(0xFFABCDEF.toInt())

    player.clearVariableOverride("color.holo_blue_bright")
    assertThat(player.activeContext!!.getColor(50)).isEqualTo(0xFF00DDFF.toInt())

    // Negative control: SystemColorPalette.NONE leaves placeholder 0x00000000 untouched.
    val nonePlayer =
      TerminalDocumentPlayer(
        profile = stubProfile,
        systemColorPalette = SystemColorPalette.NONE,
      )
    nonePlayer.load(bytes)
    assertThat(nonePlayer.activeContext!!.getColor(50)).isEqualTo(0x00000000)
  }

  @Test
  fun setVariableOverride_preLoadAndMultiOverrideClear_preservesPrecedenceAndIsolation() {
    val bytes = encodeDocument { wb ->
      NamedVariable.apply(wb, 50, NamedVariable.COLOR_TYPE, "color.holo_blue_bright")
      ColorConstant.apply(wb, 50, 0x00000000)
      NamedVariable.apply(wb, 51, NamedVariable.COLOR_TYPE, "color.holo_red_dark")
      ColorConstant.apply(wb, 51, 0x00000000)
    }

    val player = TerminalDocumentPlayer(stubProfile)
    player.setVariableOverride("color.holo_blue_bright", TerminalColor.Rgb(0xFF123456.toInt()))
    player.setVariableOverride("color.holo_red_dark", TerminalColor.Rgb(0xFF654321.toInt()))
    player.load(bytes)

    // Pre-load explicit overrides beat palette defaults on both tokens.
    assertThat(player.activeContext!!.getColor(50)).isEqualTo(0xFF123456.toInt())
    assertThat(player.activeContext!!.getColor(51)).isEqualTo(0xFF654321.toInt())

    // Clearing one restores its palette default without clobbering the other explicit override.
    player.clearVariableOverride("color.holo_blue_bright")
    assertThat(player.activeContext!!.getColor(50)).isEqualTo(0xFF00DDFF.toInt())
    assertThat(player.activeContext!!.getColor(51)).isEqualTo(0xFF654321.toInt())
  }

  @Test
  fun onLoadVariableName_freshStateAndClearVariables_retainsThenClearsDefaultColorIds() {
    val ctx = TerminalRemoteContext(systemColorPalette = SystemColorPalette.ANDROID_MATERIAL)
    // Simulate a replaced RemoteComposeState whose remoteContext is null before onLoadVariableName.
    ctx.mRemoteComposeState = androidx.compose.remote.core.RemoteComposeState()
    ctx.loadVariableName("color.holo_blue_bright", 60, NamedVariable.COLOR_TYPE)
    ctx.loadColor(60, 0x00000000)
    assertThat(ctx.getColor(60)).isEqualTo(0xFF00DDFF.toInt())

    // Explicit override then clear must restore the palette color (regression for
    // ensureStateContext).
    ctx.setNamedColorOverride("color.holo_blue_bright", 0xFFAA5500.toInt())
    assertThat(ctx.getColor(60)).isEqualTo(0xFFAA5500.toInt())
    ctx.clearNamedColorOverride("color.holo_blue_bright")
    assertThat(ctx.getColor(60)).isEqualTo(0xFF00DDFF.toInt())

    // clearVariables() clears defaultColorIds so subsequent plain loadColor uses the document
    // value.
    ctx.clearVariables()
    ctx.loadColor(60, 0xFF010203.toInt())
    assertThat(ctx.getColor(60)).isEqualTo(0xFF010203.toInt())
  }

  private fun encodeDocument(body: (WireBuffer) -> Unit): ByteArray {
    val wb = WireBuffer()
    writeV8Header(wb, width = 100, height = 100)
    body(wb)
    return wb.buffer.copyOf(wb.size)
  }
}
