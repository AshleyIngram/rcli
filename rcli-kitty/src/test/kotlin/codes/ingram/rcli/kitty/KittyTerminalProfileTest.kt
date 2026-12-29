package codes.ingram.rcli.kitty

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.Operations
import codes.ingram.rcli.core.context.TerminalRemoteContext
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.SupportLevel
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CursorState
import codes.ingram.rcli.core.surface.GraphicsLayer
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import codes.ingram.rcli.kitty.paint.KittyHybridPaintContext
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class KittyTerminalProfileTest {
  @Test
  fun classifiedOpcodes_allKnownCoreDocumentOperations_covers184OpcodesExactly() {
    val apiLevel = CoreDocument.getDocumentApiLevel()
    val knownOpcodes = checkNotNull(Operations.getAllKnownOperations(apiLevel)).keySet().toSet()
    val profile = KittyTerminalProfile()
    val otherProfile = KittyTerminalProfile(ansiLevel = AnsiLevel.ANSI256)

    assertThat(knownOpcodes).hasSize(184)
    assertThat(profile.classifiedOpcodes.keys).isEqualTo(knownOpcodes)
    assertThat(profile.classifiedOpcodes.keys.toList()).isInOrder()
    assertThat(profile.classifiedOpcodes).isSameInstanceAs(otherProfile.classifiedOpcodes)

    val counts = profile.classifiedOpcodes.values.groupingBy { it }.eachCount()
    assertThat(counts[SupportLevel.SUPPORTED]).isEqualTo(164)
    assertThat(counts[SupportLevel.APPROXIMATED]).isEqualTo(3)
    assertThat(counts[SupportLevel.UNSUPPORTED]).isEqualTo(17)

    for ((opcode, level) in profile.classifiedOpcodes) {
      assertThat(profile.opcodeSupport(opcode)).isEqualTo(level)
    }

    @Suppress("UNCHECKED_CAST")
    val mutableView = profile.classifiedOpcodes as MutableMap<Int, SupportLevel>
    assertThrows(UnsupportedOperationException::class.java) {
      mutableView[9999] = SupportLevel.SUPPORTED
    }
    assertThrows(UnsupportedOperationException::class.java) { mutableView.clear() }
  }

  @Test
  fun opcodeSupport_upgradedHybridOpcodes_returnsSupported() {
    val profile = KittyTerminalProfile()
    val upgradedOpcodes =
      listOf(
        // Vector & bitmap
        Operations.DRAW_PATH,
        Operations.DRAW_CIRCLE,
        Operations.DRAW_BITMAP,
        Operations.PATH_COMBINE,
        Operations.LAYOUT_IMAGE,
        // Transform & clip
        Operations.CLIP_RECT,
        Operations.MODIFIER_CLIP_RECT,
        Operations.MATRIX_ROTATE,
        // Shapes, borders, path text, bitmap fonts
        Operations.DRAW_ROUND_RECT,
        Operations.MODIFIER_ROUNDED_CLIP_RECT,
        Operations.DRAW_TEXT_ON_PATH,
        Operations.DATA_BITMAP_FONT,
        Operations.DRAW_BITMAP_FONT_TEXT_RUN,
        // Text rendering
        Operations.DRAW_TEXT_RUN,
        Operations.DRAW_TEXT_ANCHOR,
        Operations.LAYOUT_TEXT,
        Operations.CORE_TEXT,
        Operations.TEXT_STYLE,
        // Skiko-exclusive upgrades (UNSUPPORTED -> SUPPORTED)
        Operations.CLIP_PATH,
        Operations.MODIFIER_CLIP_PATH,
        Operations.ADD_MESH_2D,
        Operations.DRAW_MESH_2D,
        Operations.MATRIX_FROM_PATH,
        Operations.DATA_FONT,
        Operations.MODIFIER_GRAPHICS_LAYER,
        Operations.DRAW_BITMAP_FONT_TEXT_RUN_ON_PATH,
        Operations.DRAW_TO_BITMAP,
      )

    for (opcode in upgradedOpcodes) {
      assertThat(profile.opcodeSupport(opcode)).isEqualTo(SupportLevel.SUPPORTED)
    }
  }

  @Test
  fun opcodeSupport_approximatedAndUnsupportedAndUnknownOpcodes_returnsExpectedLevels() {
    val profile = KittyTerminalProfile()

    // Kept APPROXIMATED (3)
    assertThat(profile.opcodeSupport(Operations.TEXT_MEASURE)).isEqualTo(SupportLevel.APPROXIMATED)
    assertThat(profile.opcodeSupport(Operations.ATTRIBUTE_TEXT))
      .isEqualTo(SupportLevel.APPROXIMATED)
    assertThat(profile.opcodeSupport(Operations.DRAW_TEXT_ON_CIRCLE))
      .isEqualTo(SupportLevel.APPROXIMATED)

    // Kept UNSUPPORTED (17)
    val expectedUnsupported =
      listOf(
        Operations.DATA_SHADER,
        Operations.LAYOUT_CUSTOM,
        Operations.MATRIX_FROM_MESH_2D,
        Operations.PLAY_SOUND,
        Operations.DATA_SOUND,
        Operations.SOUND_EXPRESSION,
        Operations.HAPTIC_FEEDBACK,
        Operations.DEFINE_MESH_3D,
        Operations.SET_CAMERA_3D,
        Operations.MATRIX_3D_OP,
        Operations.DRAW_MESH_3D,
        Operations.PAINT_3D_STATE,
        Operations.SET_LIGHTS_3D,
        Operations.VECTOR_EXPRESSION,
        Operations.MESH_EXPRESSION_3D,
        Operations.SET_TEXTURE_3D,
        Operations.MESH_PRIMITIVE_3D,
      )
    assertThat(expectedUnsupported).hasSize(17)
    for (opcode in expectedUnsupported) {
      assertThat(profile.classifiedOpcodes).containsKey(opcode)
      assertThat(profile.opcodeSupport(opcode)).isEqualTo(SupportLevel.UNSUPPORTED)
    }

    // Negative controls: unknown/out-of-range opcodes fall back to UNSUPPORTED without being in map
    val unknownOpcodes = listOf(Int.MIN_VALUE, -1, 1, 9999, Int.MAX_VALUE)
    for (opcode in unknownOpcodes) {
      assertThat(profile.classifiedOpcodes).doesNotContainKey(opcode)
      assertThat(profile.opcodeSupport(opcode)).isEqualTo(SupportLevel.UNSUPPORTED)
    }
  }

  @Test
  fun capabilities_defaultAndCustomFlags_reflectsConfiguredValues() {
    val defaultProfile = KittyTerminalProfile()
    assertThat(defaultProfile.id).isEqualTo(KittyTerminalProfile.PROFILE_ID)
    assertThat(defaultProfile.id).isEqualTo("kitty")
    val defaultCaps = defaultProfile.capabilities
    assertThat(defaultCaps.ansiLevel).isEqualTo(AnsiLevel.TRUECOLOR)
    assertThat(defaultCaps.inlineGraphics).isTrue()
    assertThat(defaultCaps.synchronizedOutput).isTrue()
    assertThat(defaultCaps.variableTextSizing).isTrue()
    assertThat(defaultCaps.extendedUnderlines).isTrue()
    assertThat(defaultCaps.themeEvents).isTrue()
    assertThat(defaultCaps.extendedKeyboard).isTrue()

    // Negative control: explicitly disabling optional capabilities propagates cleanly.
    val restricted =
      KittyTerminalProfile(
        ansiLevel = AnsiLevel.ANSI256,
        variableTextSizing = false,
        allowFractionalTextSizing = false,
        synchronizedOutput = false,
        extendedUnderlines = false,
        themeEvents = false,
        extendedKeyboard = false,
      )
    val restrictedCaps = restricted.capabilities
    assertThat(restrictedCaps.ansiLevel).isEqualTo(AnsiLevel.ANSI256)
    assertThat(restrictedCaps.inlineGraphics).isTrue()
    assertThat(restrictedCaps.variableTextSizing).isFalse()
    assertThat(restrictedCaps.synchronizedOutput).isFalse()
    assertThat(restrictedCaps.extendedUnderlines).isFalse()
    assertThat(restrictedCaps.themeEvents).isFalse()
    assertThat(restrictedCaps.extendedKeyboard).isFalse()
  }

  @Test
  fun createPaintContext_configuredProfile_returnsKittyHybridPaintContextWithMatchingFlags() {
    val profile =
      KittyTerminalProfile(variableTextSizing = false, allowFractionalTextSizing = false)
    val context = TerminalRemoteContext()
    val metrics = TerminalMetrics(columns = 20, rows = 8)
    val surface = FakeTerminalSurfaceWriter(columns = metrics.columns, rows = metrics.rows)

    val paintContext = profile.createPaintContext(context, metrics, surface)
    assertThat(paintContext).isInstanceOf(KittyHybridPaintContext::class.java)
    val hybrid = paintContext as KittyHybridPaintContext
    hybrid.use {
      assertThat(it.variableTextSizing).isFalse()
      assertThat(it.allowFractionalTextSizing).isFalse()
      it.drawCircle(40f, 40f, 16f)
      it.endFrame()
    }
    val frame = surface.buildFrame()
    assertThat(frame.graphicsLayers).isNotEmpty()
  }

  private class FakeTerminalSurfaceWriter(columns: Int, rows: Int) : TerminalSurfaceWriter {
    override val grid: CellGrid = CellGrid(columns, rows)
    private val layers = mutableListOf<GraphicsLayer>()
    private var cursor: CursorState? = null

    override fun addGraphicsLayer(layer: GraphicsLayer) {
      layers.add(layer)
    }

    override fun setCursor(cursor: CursorState?) {
      this.cursor = cursor
    }

    override fun buildFrame(): TerminalFrame =
      TerminalFrame(grid.snapshot(), layers.toList(), cursor)
  }
}
