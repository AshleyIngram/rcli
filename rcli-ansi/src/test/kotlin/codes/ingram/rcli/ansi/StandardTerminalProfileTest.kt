package codes.ingram.rcli.ansi

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.RcProfiles
import androidx.compose.remote.core.RemoteComposeBuffer
import androidx.compose.remote.core.operations.BitmapData
import androidx.compose.remote.core.operations.ClipPath
import androidx.compose.remote.core.operations.DrawBitmap
import androidx.compose.remote.core.operations.DrawCircle
import androidx.compose.remote.core.operations.DrawLine
import androidx.compose.remote.core.operations.DrawRoundRect
import androidx.compose.remote.core.operations.HapticFeedback
import androidx.compose.remote.core.operations.Header
import androidx.compose.remote.core.operations.PaintData
import androidx.compose.remote.core.operations.TextData
import androidx.compose.remote.core.operations.Theme
import androidx.compose.remote.core.operations.layout.ContainerEnd
import androidx.compose.remote.core.operations.layout.RootLayoutComponent
import androidx.compose.remote.core.operations.layout.managers.ColumnLayout
import androidx.compose.remote.core.operations.layout.managers.CoreText
import androidx.compose.remote.core.operations.layout.modifiers.DimensionModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.HeightModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.PaddingModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.WidthModifierOperation
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.ansi.emit.AnsiDiffEmitter
import codes.ingram.rcli.ansi.paint.StandardPaintContext
import codes.ingram.rcli.core.context.TerminalRemoteContext
import codes.ingram.rcli.core.inspect.DocumentInspector
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.SupportLevel
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CursorState
import codes.ingram.rcli.core.surface.GraphicsLayer
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class StandardTerminalProfileTest {
  @Test
  fun classifiedOpcodes_allKnownCoreDocumentOperations_coversEveryOpcodeExactly() {
    val apiLevel = CoreDocument.getDocumentApiLevel()
    val knownMap = checkNotNull(Operations.getAllKnownOperations(apiLevel))
    val knownOpcodes = knownMap.keySet().toSet()
    val profile = StandardTerminalProfile()
    val otherProfile = StandardTerminalProfile(ansiLevel = AnsiLevel.ANSI16)

    assertThat(knownOpcodes).hasSize(184)
    assertThat(profile.classifiedOpcodes.keys).isEqualTo(knownOpcodes)
    assertThat(profile.classifiedOpcodes.keys.toList()).isInOrder()
    assertThat(profile.classifiedOpcodes).isSameInstanceAs(otherProfile.classifiedOpcodes)
    val countsByLevel = profile.classifiedOpcodes.values.groupingBy { it }.eachCount()
    assertThat(countsByLevel[SupportLevel.SUPPORTED]).isEqualTo(113)
    assertThat(countsByLevel[SupportLevel.APPROXIMATED]).isEqualTo(50)
    assertThat(countsByLevel[SupportLevel.UNSUPPORTED]).isEqualTo(21)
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
  fun opcodeSupport_coreEngineAndLayoutOpcodes_returnsSupported() {
    val profile = StandardTerminalProfile()
    val expectedSupported =
      listOf(
        Operations.HEADER,
        Operations.THEME,
        Operations.ROOT_CONTENT_BEHAVIOR,
        Operations.ROOT_CONTENT_DESCRIPTION,
        Operations.PAINT_VALUES,
        Operations.DATA_FLOAT,
        Operations.ANIMATED_FLOAT,
        Operations.DATA_INT,
        Operations.INTEGER_EXPRESSION,
        Operations.DATA_BOOLEAN,
        Operations.DATA_LONG,
        Operations.DATA_TEXT,
        Operations.NAMED_VARIABLE,
        Operations.COLOR_CONSTANT,
        Operations.COLOR_EXPRESSIONS,
        Operations.COLOR_THEME,
        Operations.TEXT_FROM_FLOAT,
        Operations.TEXT_MERGE,
        Operations.TEXT_SUBTEXT,
        Operations.TEXT_LENGTH,
        Operations.TEXT_TRANSFORM,
        Operations.TOUCH_EXPRESSION,
        Operations.CONDITIONAL_OPERATIONS,
        Operations.LOOP_START,
        Operations.PARTICLE_DEFINE,
        Operations.PARTICLE_LOOP,
        Operations.MATRIX_CONSTANT,
        Operations.MATRIX_EXPRESSION,
        Operations.MATRIX_VECTOR_MATH,
        Operations.WAKE_IN,
        Operations.HOST_ACTION,
        Operations.HOST_NAMED_ACTION,
        Operations.VALUE_FLOAT_CHANGE_ACTION,
        Operations.MACRO_DEFINE,
        Operations.MACRO_CALL,
        Operations.LAYOUT_ROOT,
        Operations.LAYOUT_BOX,
        Operations.LAYOUT_ROW,
        Operations.LAYOUT_COLUMN,
        Operations.LAYOUT_FLOW,
        Operations.LAYOUT_FIT_BOX,
        Operations.LAYOUT_STATE,
        Operations.LAYOUT_COLLAPSIBLE_ROW,
        Operations.LAYOUT_COLLAPSIBLE_COLUMN,
        Operations.LAYOUT_CANVAS,
        Operations.LAYOUT_TEXT_INPUT,
        Operations.LAYOUT_RC_DOC,
        Operations.DRAW_CONTENT,
        Operations.MODIFIER_DRAW_CONTENT,
        Operations.MODIFIER_WIDTH,
        Operations.MODIFIER_HEIGHT,
        Operations.MODIFIER_PADDING,
        Operations.MODIFIER_VISIBILITY,
        Operations.MODIFIER_CLICK,
        Operations.MODIFIER_SCROLL,
        Operations.MODIFIER_OFFSET,
        Operations.MODIFIER_ZINDEX,
        Operations.ACCESSIBILITY_SEMANTICS,
        Operations.CONTAINER_END,
      )

    for (opcode in expectedSupported) {
      assertThat(profile.opcodeSupport(opcode)).isEqualTo(SupportLevel.SUPPORTED)
    }

    // Negative controls: cell-snapped clip modifiers, monospace text bounds measurement/attributes,
    // and ignored embedded fonts must not be overstated as SUPPORTED.
    assertThat(profile.opcodeSupport(Operations.MODIFIER_CLIP_RECT))
      .isNotEqualTo(SupportLevel.SUPPORTED)
    assertThat(profile.opcodeSupport(Operations.TEXT_MEASURE)).isNotEqualTo(SupportLevel.SUPPORTED)
    assertThat(profile.opcodeSupport(Operations.ATTRIBUTE_TEXT))
      .isNotEqualTo(SupportLevel.SUPPORTED)
    assertThat(profile.opcodeSupport(Operations.DATA_FONT)).isNotEqualTo(SupportLevel.SUPPORTED)
  }

  @Test
  fun opcodeSupport_drawingVectorBitmapAndTransformOpcodes_returnsApproximated() {
    val profile = StandardTerminalProfile()
    val expectedApproximated =
      listOf(
        Operations.CORE_TEXT,
        Operations.LAYOUT_TEXT,
        Operations.TEXT_STYLE,
        Operations.TEXT_MEASURE,
        Operations.ATTRIBUTE_TEXT,
        Operations.DRAW_TEXT_RUN,
        Operations.DRAW_TEXT_ANCHOR,
        Operations.DRAW_TEXT_ON_PATH,
        Operations.DRAW_TEXT_ON_CIRCLE,
        Operations.DATA_BITMAP_FONT,
        Operations.BITMAP_TEXT_MEASURE,
        Operations.DRAW_BITMAP_FONT_TEXT_RUN,
        Operations.DRAW_BITMAP_TEXT_ANCHORED,
        Operations.DRAW_RECT,
        Operations.DRAW_ROUND_RECT,
        Operations.MODIFIER_BACKGROUND,
        Operations.MODIFIER_BORDER,
        Operations.MODIFIER_ROUNDED_CLIP_RECT,
        Operations.MODIFIER_RIPPLE,
        Operations.DRAW_LINE,
        Operations.DRAW_CIRCLE,
        Operations.DRAW_OVAL,
        Operations.DRAW_ARC,
        Operations.DRAW_SECTOR,
        Operations.DATA_PATH,
        Operations.DRAW_PATH,
        Operations.DRAW_TWEEN_PATH,
        Operations.PATH_CREATE,
        Operations.PATH_ADD,
        Operations.PATH_TWEEN,
        Operations.PATH_COMBINE,
        Operations.PATH_EXPRESSION,
        Operations.DATA_BITMAP,
        Operations.LAYOUT_IMAGE,
        Operations.DRAW_BITMAP,
        Operations.DRAW_BITMAP_INT,
        Operations.DRAW_BITMAP_SCALED,
        Operations.DRAW_TO_BITMAP,
        Operations.CLIP_RECT,
        Operations.CLIP_PATH,
        Operations.MODIFIER_CLIP_RECT,
        Operations.MODIFIER_CLIP_PATH,
        Operations.MATRIX_SAVE,
        Operations.MATRIX_RESTORE,
        Operations.MATRIX_TRANSLATE,
        Operations.MATRIX_SCALE,
        Operations.MATRIX_ROTATE,
        Operations.MATRIX_SKEW,
        Operations.MATRIX_FROM_PATH,
        Operations.MODIFIER_GRAPHICS_LAYER,
      )

    assertThat(expectedApproximated).hasSize(50)
    for (opcode in expectedApproximated) {
      assertThat(profile.opcodeSupport(opcode)).isEqualTo(SupportLevel.APPROXIMATED)
    }
    assertThat(profile.opcodeSupport(Operations.MODIFIER_CLIP_RECT))
      .isEqualTo(profile.opcodeSupport(Operations.CLIP_RECT))
    assertThat(profile.opcodeSupport(Operations.ATTRIBUTE_TEXT))
      .isEqualTo(SupportLevel.APPROXIMATED)
    assertThat(profile.opcodeSupport(Operations.ATTRIBUTE_TEXT))
      .isEqualTo(profile.opcodeSupport(Operations.TEXT_MEASURE))
    assertThat(profile.opcodeSupport(Operations.ATTRIBUTE_TEXT))
      .isNotEqualTo(SupportLevel.SUPPORTED)
    assertThat(profile.opcodeSupport(Operations.TEXT_LENGTH)).isEqualTo(SupportLevel.SUPPORTED)
    assertThat(profile.opcodeSupport(Operations.DATA_FONT)).isNotEqualTo(SupportLevel.APPROXIMATED)
  }

  @Test
  fun opcodeSupport_shadersFonts3dAudioHapticsAndUnknownOpcodes_returnsUnsupported() {
    val profile = StandardTerminalProfile()
    val expectedClassifiedUnsupported =
      listOf(
        Operations.DATA_SHADER,
        Operations.DATA_FONT,
        Operations.DRAW_BITMAP_FONT_TEXT_RUN_ON_PATH,
        Operations.LAYOUT_CUSTOM,
        Operations.ADD_MESH_2D,
        Operations.DRAW_MESH_2D,
        Operations.MATRIX_FROM_MESH_2D,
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
        Operations.DATA_SOUND,
        Operations.SOUND_EXPRESSION,
        Operations.PLAY_SOUND,
        Operations.HAPTIC_FEEDBACK,
      )

    assertThat(expectedClassifiedUnsupported).hasSize(21)
    for (opcode in expectedClassifiedUnsupported) {
      assertThat(profile.classifiedOpcodes).containsKey(opcode)
      assertThat(profile.opcodeSupport(opcode)).isEqualTo(SupportLevel.UNSUPPORTED)
    }
    assertThat(profile.opcodeSupport(Operations.DATA_FONT))
      .isEqualTo(profile.opcodeSupport(Operations.DATA_SHADER))
    assertThat(profile.opcodeSupport(Operations.MODIFIER_CLIP_RECT))
      .isEqualTo(SupportLevel.APPROXIMATED)
    assertThat(profile.opcodeSupport(Operations.TEXT_MEASURE)).isEqualTo(SupportLevel.APPROXIMATED)
    assertThat(profile.opcodeSupport(Operations.ATTRIBUTE_TEXT))
      .isEqualTo(SupportLevel.APPROXIMATED)

    // Negative controls: unregistered / out-of-range opcodes fall back to UNSUPPORTED without
    // polluting classifiedOpcodes.
    val unknownOpcodes =
      listOf(
        Int.MIN_VALUE,
        -1,
        1,
        Operations.LOAD_BITMAP,
        Operations.MATRIX_SET,
        Operations.UPDATE,
        Operations.EXTENDED_OPCODE,
        9999,
        Int.MAX_VALUE,
      )
    for (opcode in unknownOpcodes) {
      assertThat(profile.classifiedOpcodes).doesNotContainKey(opcode)
      assertThat(profile.opcodeSupport(opcode)).isEqualTo(SupportLevel.UNSUPPORTED)
    }
  }

  @Test
  fun capabilities_allAnsiLevels_reflectsConfiguredLevelWithBaselineFlags() {
    val defaultProfile = StandardTerminalProfile()
    assertThat(defaultProfile.id).isEqualTo(StandardTerminalProfile.PROFILE_ID)
    assertThat(defaultProfile.id).isEqualTo("standard")
    assertThat(defaultProfile.ansiLevel).isEqualTo(AnsiLevel.TRUECOLOR)
    assertThat(defaultProfile.useQuadrantCanvas).isFalse()

    for (level in AnsiLevel.entries) {
      val profile = StandardTerminalProfile(ansiLevel = level, useQuadrantCanvas = true)
      val caps = profile.capabilities
      assertThat(profile.id).isEqualTo("standard")
      assertThat(caps.ansiLevel).isEqualTo(level)
      assertThat(caps.synchronizedOutput).isFalse()
      assertThat(caps.themeEvents).isFalse()
      assertThat(caps.inlineGraphics).isFalse()
      assertThat(caps.extendedKeyboard).isFalse()
      assertThat(caps.variableTextSizing).isFalse()
      assertThat(caps.extendedUnderlines).isFalse()
    }

    // Value equality and hashCode contracts (including negative controls).
    val truecolorDefault = StandardTerminalProfile(AnsiLevel.TRUECOLOR, useQuadrantCanvas = false)
    val ansi256 = StandardTerminalProfile(AnsiLevel.ANSI256, useQuadrantCanvas = false)
    val quadrantEnabled = StandardTerminalProfile(AnsiLevel.TRUECOLOR, useQuadrantCanvas = true)
    assertThat(defaultProfile).isEqualTo(truecolorDefault)
    assertThat(defaultProfile.hashCode()).isEqualTo(truecolorDefault.hashCode())
    assertThat(defaultProfile).isNotEqualTo(ansi256)
    assertThat(defaultProfile).isNotEqualTo(quadrantEnabled)
    assertThat(defaultProfile).isNotEqualTo("standard")
    assertThat(defaultProfile.toString()).contains("ansiLevel=TRUECOLOR")
    assertThat(defaultProfile.toString()).contains("useQuadrantCanvas=false")
  }

  @Test
  fun createPaintContext_validDocumentAndInspector_rendersAndProducesCompatibilityReport() {
    val truecolorProfile = StandardTerminalProfile(ansiLevel = AnsiLevel.TRUECOLOR)
    val ansi16Profile = StandardTerminalProfile(ansiLevel = AnsiLevel.ANSI16)
    val document = buildShowcaseDocument()

    val inspection = DocumentInspector.inspect(document, truecolorProfile)
    val report = inspection.compatibilityReport
    val byOpcode = report.diagnostics.associateBy { it.opcode }

    assertThat(report.profileId).isEqualTo("standard")
    assertThat(report.isFullySupported).isFalse()
    assertThat(report.supportedOpcodeCount).isGreaterThan(0)
    assertThat(report.approximatedOpcodeCount).isGreaterThan(0)
    assertThat(report.unsupportedOpcodeCount).isEqualTo(1)
    assertThat(byOpcode.getValue(Operations.HEADER).supportLevel).isEqualTo(SupportLevel.SUPPORTED)
    assertThat(byOpcode.getValue(Operations.LAYOUT_ROOT).supportLevel)
      .isEqualTo(SupportLevel.SUPPORTED)
    assertThat(byOpcode.getValue(Operations.CORE_TEXT).supportLevel)
      .isEqualTo(SupportLevel.APPROXIMATED)
    assertThat(byOpcode.getValue(Operations.DRAW_ROUND_RECT).supportLevel)
      .isEqualTo(SupportLevel.APPROXIMATED)
    assertThat(byOpcode.getValue(Operations.DRAW_CIRCLE).supportLevel)
      .isEqualTo(SupportLevel.APPROXIMATED)
    assertThat(byOpcode.getValue(Operations.DRAW_BITMAP).supportLevel)
      .isEqualTo(SupportLevel.APPROXIMATED)
    assertThat(byOpcode.getValue(Operations.HAPTIC_FEEDBACK).supportLevel)
      .isEqualTo(SupportLevel.UNSUPPORTED)
    assertThat(byOpcode.getValue(Operations.CLIP_PATH).supportLevel)
      .isEqualTo(SupportLevel.APPROXIMATED)

    val metrics = TerminalMetrics(columns = 44, rows = 14)
    val surface = FakeTerminalSurfaceWriter(columns = metrics.columns, rows = metrics.rows)
    val context = TerminalRemoteContext()
    val paintContext = truecolorProfile.createPaintContext(context, metrics, surface)
    assertThat(paintContext).isInstanceOf(StandardPaintContext::class.java)

    context.setPaintContext(paintContext)
    context.mWidth = metrics.viewportPixelWidth
    context.mHeight = metrics.viewportPixelHeight
    context.density = metrics.density
    document.initializeContext(context)
    document.paint(context, Theme.DARK)

    val snapshot = surface.grid.snapshot()
    val renderedText =
      (0 until snapshot.rows).joinToString("\n") { row ->
        (0 until snapshot.columns).joinToString("") { col -> snapshot[col, row].grapheme }
      }
    assertThat(renderedText).contains("Standard Profile")
    assertThat(renderedText).contains("╭")
    assertThat(renderedText).contains("╯")
    val hasBraille = renderedText.any { ch -> ch in '\u2800'..'\u28FF' && ch != '\u2800' }
    assertThat(hasBraille).isTrue()
    val hasHalfBlock = renderedText.any { ch -> ch == '\u2580' || ch == '\u2584' }
    assertThat(hasHalfBlock).isTrue()

    val supportedOnlyDoc = buildSupportedOnlyDocument()
    val supportedOnlyReport =
      DocumentInspector.buildCompatibilityReport(supportedOnlyDoc, truecolorProfile)
    assertThat(supportedOnlyReport.isFullySupported).isTrue()
    assertThat(supportedOnlyReport.supportedOpcodeCount).isGreaterThan(0)
    assertThat(supportedOnlyReport.approximatedOpcodeCount).isEqualTo(0)
    assertThat(supportedOnlyReport.unsupportedOpcodeCount).isEqualTo(0)

    val truecolorAnsi =
      AnsiDiffEmitter(ansiLevel = truecolorProfile.capabilities.ansiLevel).emitFull(snapshot)
    val ansi16Output =
      AnsiDiffEmitter(ansiLevel = ansi16Profile.capabilities.ansiLevel).emitFull(snapshot)
    assertThat(truecolorAnsi).contains("Standard Profile")
    assertThat(truecolorAnsi).contains("38;2;")
    assertThat(ansi16Output).contains("Standard Profile")
    assertThat(ansi16Output).doesNotContain("38;2;")
  }

  private fun buildSupportedOnlyDocument(): CoreDocument {
    val rcBuf = createV8Buffer(width = 160, height = 64)
    val wb = rcBuf.buffer
    TextData.apply(wb, 10, "Metadata")
    RootLayoutComponent.apply(wb, 1)
    ColumnLayout.apply(wb, 2, -1, 0, 0, 0f)
    WidthModifierOperation.apply(wb, DimensionModifierOperation.Type.EXACT.ordinal, 160f)
    HeightModifierOperation.apply(wb, DimensionModifierOperation.Type.EXACT.ordinal, 64f)
    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)
    return inflateBuffer(rcBuf)
  }

  private fun buildShowcaseDocument(): CoreDocument {
    val rcBuf = createV8Buffer(width = 352, height = 224)
    val wb = rcBuf.buffer
    TextData.apply(wb, 10, "Standard Profile")
    BitmapData.apply(
      wb,
      20,
      BitmapData.TYPE_RAW8888,
      4.toShort(),
      BitmapData.ENCODING_INLINE,
      4.toShort(),
      buildStripeBitmapBytes(),
    )
    appendShowcaseCanvasOps(rcBuf)
    HapticFeedback.apply(wb, 1)
    ClipPath.apply(wb, 999)
    appendShowcaseTitleLayout(rcBuf)
    return inflateBuffer(rcBuf)
  }

  private fun createV8Buffer(width: Int, height: Int): RemoteComposeBuffer {
    val apiLevel = CoreDocument.getDocumentApiLevel()
    val rcBuf = RemoteComposeBuffer(apiLevel)
    rcBuf.setVersion(
      apiLevel,
      RcProfiles.PROFILE_ANDROIDX,
      checkNotNull(Operations.getOperations(apiLevel, RcProfiles.PROFILE_ANDROIDX)),
    )
    rcBuf.addHeader(
      shortArrayOf(
        Header.DOC_WIDTH,
        Header.DOC_HEIGHT,
        Header.DOC_DENSITY_AT_GENERATION,
        Header.DOC_PROFILES,
      ),
      arrayOf<Any>(width, height, 1.0f, RcProfiles.PROFILE_ANDROIDX),
    )
    return rcBuf
  }

  private fun inflateBuffer(rcBuf: RemoteComposeBuffer): CoreDocument {
    val wb = rcBuf.buffer
    val bytes = wb.buffer.copyOf(wb.size)
    val parsed = RemoteComposeBuffer.fromInputStream(ByteArrayInputStream(bytes))
    return CoreDocument().apply { initFromBuffer(parsed) }
  }

  private fun buildStripeBitmapBytes(): ByteArray {
    val rawBitmap = ByteArray(4 * 4 * 4)
    for (y in 0 until 4) {
      for (x in 0 until 4) {
        val offset = (y * 4 + x) * 4
        val evenRow = y % 2 == 0
        rawBitmap[offset] = (if (evenRow) 255 else 40).toByte()
        rawBitmap[offset + 1] = (if (evenRow) 120 else 210).toByte()
        rawBitmap[offset + 2] = (if (evenRow) 60 else 255).toByte()
        rawBitmap[offset + 3] = 255.toByte()
      }
    }
    return rawBitmap
  }

  private fun appendShowcaseCanvasOps(rcBuf: RemoteComposeBuffer) {
    val wb = rcBuf.buffer
    val cardFill =
      PaintBundle().apply {
        setStyle(PaintBundle.STYLE_FILL)
        setColor(0xFF161B22.toInt())
      }
    val borderStroke =
      PaintBundle().apply {
        setStyle(PaintBundle.STYLE_STROKE)
        setColor(0xFF58A6FF.toInt())
        setStrokeWidth(1f)
      }
    val vectorStroke =
      PaintBundle().apply {
        setStyle(PaintBundle.STYLE_STROKE)
        setColor(0xFF3FB950.toInt())
        setStrokeWidth(1f)
      }
    PaintData.apply(wb, cardFill)
    DrawRoundRect.apply(wb, 8f, 16f, 344f, 208f, 8f, 8f)
    PaintData.apply(wb, borderStroke)
    DrawRoundRect.apply(wb, 8f, 16f, 344f, 208f, 8f, 8f)
    PaintData.apply(wb, vectorStroke)
    DrawLine.apply(wb, 24f, 160f, 160f, 112f)
    DrawCircle.apply(wb, 224f, 136f, 36f)
    DrawBitmap.apply(wb, 20, 280f, 128f, 328f, 160f, 0)
  }

  private fun appendShowcaseTitleLayout(rcBuf: RemoteComposeBuffer) {
    val wb = rcBuf.buffer
    RootLayoutComponent.apply(wb, 1)
    ColumnLayout.apply(wb, 2, -1, 0, 0, 0f)
    WidthModifierOperation.apply(wb, DimensionModifierOperation.Type.FILL.ordinal, 352f)
    HeightModifierOperation.apply(wb, DimensionModifierOperation.Type.FILL.ordinal, 224f)
    PaddingModifierOperation.apply(wb, 24f, 32f, 16f, 16f)
    CoreText.apply(
      wb,
      3,
      -1,
      10,
      0xFFE6EDF3.toInt(),
      -1,
      16f,
      -1f,
      -1f,
      0,
      700f,
      -1,
      CoreText.TEXT_ALIGN_LEFT,
      CoreText.OVERFLOW_CLIP,
      1,
      0f,
      0f,
      1f,
      0,
      0,
      0,
      false,
      false,
      null,
      null,
      false,
      0,
      -1,
    )
    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)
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
