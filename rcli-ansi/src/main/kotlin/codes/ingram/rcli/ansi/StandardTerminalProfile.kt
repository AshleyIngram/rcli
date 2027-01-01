package codes.ingram.rcli.ansi

import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RemoteContext
import codes.ingram.rcli.ansi.paint.StandardPaintContext
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.ProfileCapabilities
import codes.ingram.rcli.core.profile.SupportLevel
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import java.util.Collections

/**
 * Standard VT100/ANSI + Unicode character-cell [TerminalProfile] (`id = "standard"`).
 *
 * Targets baseline terminals without Kitty Graphics, OSC 66 text sizing, or extended Kitty
 * keyboard/underline protocols. Declares an explicit [SupportLevel] for every wire operation
 * registered in `Operations.getAllKnownOperations(CoreDocument.getDocumentApiLevel())` aligned with
 * the actual runtime capabilities of `TerminalRemoteContext` and [StandardPaintContext]:
 * - [SupportLevel.SUPPORTED]: Core protocol, expressions, data/state, actions, macros, layout
 *   managers, and structural modifiers executed faithfully by `remote-core`.
 * - [SupportLevel.APPROXIMATED]: Visual drawing primitives and metrics rendered through
 *   deterministic cell-grid fallbacks (monospace text measurement/drawing, box-drawing
 *   rects/borders, 2x4 Braille vector paths/shapes, half-block RGB bitmaps, cell-snapped
 *   rectangular clips, and 2D affine transforms).
 * - [SupportLevel.UNSUPPORTED]: Operations parsed safely without stream desync that have no
 *   rendering or side-effect support in the Standard ANSI profile (AGSL shaders, custom embedded
 *   fonts, 2D/3D meshes, experimental 3D / vector-expression reserved opcodes, audio/sound,
 *   haptics, native custom views, path clipping, path-tangent matrices, offscreen bitmap targets,
 *   and graphics layers).
 *
 * @property ansiLevel Target ANSI color quantization depth exposed via [capabilities].
 * @property useQuadrantCanvas Configuration flag reserved for optional 2x2 quadrant sub-cell vector
 *   rendering; Wave 1 [StandardPaintContext] renders vector shapes using 2x4 Braille cells.
 * @property defaultBackdrop Optional known terminal background RGB color used to alpha-blend
 *   translucent fills, gradients, textures, bitmaps, vectors, and text over [TerminalColor.Default]
 *   cells. When `null`, translucent colors over `TerminalColor.Default` are left unblended.
 */
class StandardTerminalProfile(
  val ansiLevel: AnsiLevel = AnsiLevel.TRUECOLOR,
  val useQuadrantCanvas: Boolean = false,
  val defaultBackdrop: TerminalColor.Rgb? = null,
) : TerminalProfile {
  override val id: String = PROFILE_ID

  override val capabilities: ProfileCapabilities = ProfileCapabilities(ansiLevel = ansiLevel)

  /**
   * Unmodifiable map assigning an explicit [SupportLevel] to every known RemoteCompose wire opcode
   * for the active document API level.
   */
  val classifiedOpcodes: Map<Int, SupportLevel> = CLASSIFIED_OPCODES

  override fun opcodeSupport(opcode: Int): SupportLevel =
    classifiedOpcodes[opcode] ?: SupportLevel.UNSUPPORTED

  override fun createPaintContext(
    context: RemoteContext,
    metrics: TerminalMetrics,
    surface: TerminalSurfaceWriter,
  ): PaintContext =
    StandardPaintContext(
      context = context,
      metrics = metrics,
      surface = surface,
      defaultBackdrop = defaultBackdrop,
    )

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is StandardTerminalProfile) return false
    return ansiLevel == other.ansiLevel &&
      useQuadrantCanvas == other.useQuadrantCanvas &&
      defaultBackdrop == other.defaultBackdrop
  }

  override fun hashCode(): Int {
    var result = 31 * ansiLevel.hashCode() + useQuadrantCanvas.hashCode()
    result = 31 * result + (defaultBackdrop?.hashCode() ?: 0)
    return result
  }

  override fun toString(): String =
    "StandardTerminalProfile(ansiLevel=$ansiLevel, useQuadrantCanvas=$useQuadrantCanvas, " +
      "defaultBackdrop=$defaultBackdrop)"

  companion object {
    /** Stable profile identifier for CLI flags, conformance reports, and IPC negotiation. */
    const val PROFILE_ID: String = "standard"

    /**
     * Core engine, wire protocol, variables, expressions, animations/particles, paint bundles,
     * actions, and Loom/macro operations executed natively by `remote-core`.
     */
    private val SUPPORTED_CORE_ENGINE_OPCODES: IntArray =
      intArrayOf(
        Operations.HEADER,
        Operations.ANIMATION_SPEC,
        Operations.PAINT_VALUES,
        Operations.BINARY_DATA,
        Operations.THEME,
        Operations.CLICK_AREA,
        Operations.ROOT_CONTENT_BEHAVIOR,
        Operations.DATA_FLOAT,
        Operations.ANIMATED_FLOAT,
        Operations.PROPERTY_BUNDLE_LOOKUP,
        Operations.DATA_TEXT,
        Operations.ROOT_CONTENT_DESCRIPTION,
        Operations.MAP_RC_DOC_VARIABLES,
        Operations.COLOR_EXPRESSIONS,
        Operations.TEXT_FROM_FLOAT,
        Operations.TEXT_MERGE,
        Operations.NAMED_VARIABLE,
        Operations.COLOR_CONSTANT,
        Operations.DATA_INT,
        Operations.REFERENCED_OPERATIONS,
        Operations.DATA_BOOLEAN,
        Operations.INTEGER_EXPRESSION,
        Operations.ID_MAP,
        Operations.ID_LIST,
        Operations.FLOAT_LIST,
        Operations.DATA_LONG,
        Operations.COMPONENT_VALUE,
        Operations.TEXT_LOOKUP,
        Operations.TEXT_LOOKUP_INT,
        Operations.DATA_MAP_LOOKUP,
        Operations.TEXT_LENGTH,
        Operations.TOUCH_EXPRESSION,
        Operations.PARTICLE_DEFINE,
        Operations.PARTICLE_LOOP,
        Operations.IMPULSE_START,
        Operations.IMPULSE_PROCESS,
        Operations.FUNCTION_CALL,
        Operations.FUNCTION_DEFINE,
        Operations.ATTRIBUTE_IMAGE,
        Operations.ATTRIBUTE_TIME,
        Operations.CONDITIONAL_OPERATIONS,
        Operations.DEBUG_MESSAGE,
        Operations.ATTRIBUTE_COLOR,
        Operations.TEXT_SUBTEXT,
        Operations.REM,
        Operations.MATRIX_CONSTANT,
        Operations.MATRIX_EXPRESSION,
        Operations.MATRIX_VECTOR_MATH,
        Operations.WAKE_IN,
        Operations.ID_LOOKUP,
        Operations.PARTICLE_COMPARE,
        Operations.COLOR_THEME,
        Operations.DYNAMIC_FLOAT_LIST,
        Operations.UPDATE_DYNAMIC_FLOAT_LIST,
        Operations.TEXT_TRANSFORM,
        Operations.HOST_ACTION,
        Operations.HOST_NAMED_ACTION,
        Operations.VALUE_INTEGER_CHANGE_ACTION,
        Operations.VALUE_STRING_CHANGE_ACTION,
        Operations.LOOP_START,
        Operations.HOST_METADATA_ACTION,
        Operations.VALUE_INTEGER_EXPRESSION_CHANGE_ACTION,
        Operations.VALUE_FLOAT_CHANGE_ACTION,
        Operations.VALUE_FLOAT_EXPRESSION_CHANGE_ACTION,
        Operations.RUN_ACTION,
        Operations.SKIP,
        Operations.MACRO_FOR_EACH,
        Operations.INCLUDE_REFERENCED_OPERATIONS,
        Operations.MACRO_DEFINE,
        Operations.MACRO_CALL,
        Operations.MACRO_ARGUMENT,
        Operations.MACRO_BLOCK,
      )

    /**
     * Layout managers, structural containers, and non-visual layout/input modifiers evaluated by
     * `remote-core` and snapped to the character-cell grid.
     */
    private val SUPPORTED_LAYOUT_AND_MODIFIER_OPCODES: IntArray =
      intArrayOf(
        Operations.COMPONENT_START,
        Operations.MODIFIER_WIDTH,
        Operations.MODIFIER_PADDING,
        Operations.MODIFIER_CLICK,
        Operations.LAYOUT_TEXT_INPUT,
        Operations.MODIFIER_HEIGHT,
        Operations.MODIFIER_MULTI_CLICK,
        Operations.MODIFIER_PROPERTY_BUNDLE,
        Operations.MODIFIER_EVENT_HANDLER,
        Operations.LAYOUT_RC_DOC,
        Operations.DRAW_CONTENT,
        Operations.CANVAS_OPERATIONS,
        Operations.MODIFIER_DRAW_CONTENT,
        Operations.LAYOUT_FIT_BOX,
        Operations.LAYOUT_ROOT,
        Operations.LAYOUT_CONTENT,
        Operations.LAYOUT_BOX,
        Operations.LAYOUT_ROW,
        Operations.LAYOUT_COLUMN,
        Operations.LAYOUT_CANVAS,
        Operations.LAYOUT_CANVAS_CONTENT,
        Operations.MODIFIER_VISIBILITY,
        Operations.CONTAINER_END,
        Operations.LAYOUT_STATE,
        Operations.MODIFIER_TOUCH_DOWN,
        Operations.MODIFIER_TOUCH_UP,
        Operations.MODIFIER_OFFSET,
        Operations.MODIFIER_ZINDEX,
        Operations.MODIFIER_TOUCH_CANCEL,
        Operations.MODIFIER_SCROLL,
        Operations.MODIFIER_MARQUEE,
        Operations.LAYOUT_COLLAPSIBLE_ROW,
        Operations.MODIFIER_WIDTH_IN,
        Operations.MODIFIER_HEIGHT_IN,
        Operations.LAYOUT_COLLAPSIBLE_COLUMN,
        Operations.MODIFIER_COLLAPSIBLE_PRIORITY,
        Operations.MODIFIER_ALIGN_BY,
        Operations.LAYOUT_COMPUTE,
        Operations.LAYOUT_FLOW,
        Operations.MODIFIER_DIMENSION_CONSTRAINTS,
        Operations.ACCESSIBILITY_SEMANTICS,
      )

    /**
     * Text layout, measurement/bounds attributes, and drawing (fixed monospace cell-grid metrics +
     * SGR attributes), bitmap-font text (drawn via half-block RGB glyphs), rectangles/borders
     * (solid fills + Unicode box-drawing), rounded rectangular clips (rectangular cell fallback),
     * and ripple overlays (Braille circle).
     */
    private val APPROXIMATED_TEXT_AND_SHAPE_OPCODES: IntArray =
      intArrayOf(
        Operations.DRAW_RECT,
        Operations.DRAW_TEXT_RUN,
        Operations.DRAW_BITMAP_FONT_TEXT_RUN,
        Operations.DRAW_ROUND_RECT,
        Operations.DRAW_TEXT_ON_PATH,
        Operations.MODIFIER_ROUNDED_CLIP_RECT,
        Operations.MODIFIER_BACKGROUND,
        Operations.DRAW_TEXT_ON_CIRCLE,
        Operations.MODIFIER_BORDER,
        Operations.DRAW_TEXT_ANCHOR,
        Operations.TEXT_MEASURE,
        Operations.ATTRIBUTE_TEXT,
        Operations.DATA_BITMAP_FONT,
        Operations.BITMAP_TEXT_MEASURE,
        Operations.DRAW_BITMAP_TEXT_ANCHORED,
        Operations.LAYOUT_TEXT,
        Operations.MODIFIER_RIPPLE,
        Operations.CORE_TEXT,
        Operations.TEXT_STYLE,
      )

    /**
     * 2D vector primitives and paths (2x4 Braille sub-cell canvas) plus bitmaps/images (half-block
     * `▀`/`▄` RGB mosaic).
     */
    private val APPROXIMATED_VECTOR_AND_BITMAP_OPCODES: IntArray =
      intArrayOf(
        Operations.DRAW_BITMAP,
        Operations.DRAW_CIRCLE,
        Operations.DRAW_LINE,
        Operations.DRAW_SECTOR,
        Operations.DRAW_OVAL,
        Operations.DRAW_BITMAP_INT,
        Operations.DATA_BITMAP,
        Operations.DATA_PATH,
        Operations.DRAW_PATH,
        Operations.DRAW_TWEEN_PATH,
        Operations.DRAW_BITMAP_SCALED,
        Operations.DRAW_ARC,
        Operations.PATH_TWEEN,
        Operations.PATH_CREATE,
        Operations.PATH_ADD,
        Operations.PATH_COMBINE,
        Operations.PATH_EXPRESSION,
        Operations.LAYOUT_IMAGE,
      )

    /**
     * Cell-snapped rectangular clips (canvas and modifier) and 2D affine transforms tracked in
     * `MatrixStack` (quantized onto character cells, Braille sub-cells, and inverse-sampled
     * bitmaps).
     */
    private val APPROXIMATED_TRANSFORM_AND_CLIP_OPCODES: IntArray =
      intArrayOf(
        Operations.CLIP_RECT,
        Operations.MODIFIER_CLIP_RECT,
        Operations.MATRIX_SCALE,
        Operations.MATRIX_TRANSLATE,
        Operations.MATRIX_SKEW,
        Operations.MATRIX_ROTATE,
        Operations.MATRIX_SAVE,
        Operations.MATRIX_RESTORE,
      )

    /**
     * Operations with no rendering or side-effect support in [StandardPaintContext] (parsed safely
     * by `remote-core` with zero stream desync): AGSL shaders, custom embedded fonts, 2D/3D meshes,
     * experimental 3D / vector-expression reserved opcodes, audio/sound, haptics, native custom
     * views, path clipping, path-tangent matrices, offscreen bitmap targets, and graphics layers.
     */
    private val UNSUPPORTED_OPCODES: IntArray =
      intArrayOf(
        Operations.CLIP_PATH,
        Operations.DATA_SHADER,
        Operations.DRAW_BITMAP_FONT_TEXT_RUN_ON_PATH,
        Operations.LAYOUT_CUSTOM,
        Operations.ADD_MESH_2D,
        Operations.DRAW_MESH_2D,
        Operations.MATRIX_FROM_MESH_2D,
        Operations.MODIFIER_CLIP_PATH,
        // Experimental 3D / vector-expression reserved opcodes
        // (registered in Operations.getAllKnownOperations)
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
        Operations.PLAY_SOUND,
        Operations.DATA_SOUND,
        Operations.HAPTIC_FEEDBACK,
        Operations.MATRIX_FROM_PATH,
        Operations.DRAW_TO_BITMAP,
        Operations.DATA_FONT,
        Operations.SOUND_EXPRESSION,
        Operations.MODIFIER_GRAPHICS_LAYER,
      )

    private val CLASSIFIED_OPCODES: Map<Int, SupportLevel> = buildClassifiedOpcodes()

    private fun buildClassifiedOpcodes(): Map<Int, SupportLevel> {
      val entries = LinkedHashMap<Int, SupportLevel>()
      registerGroup(entries, SUPPORTED_CORE_ENGINE_OPCODES, SupportLevel.SUPPORTED)
      registerGroup(entries, SUPPORTED_LAYOUT_AND_MODIFIER_OPCODES, SupportLevel.SUPPORTED)
      registerGroup(entries, APPROXIMATED_TEXT_AND_SHAPE_OPCODES, SupportLevel.APPROXIMATED)
      registerGroup(entries, APPROXIMATED_VECTOR_AND_BITMAP_OPCODES, SupportLevel.APPROXIMATED)
      registerGroup(entries, APPROXIMATED_TRANSFORM_AND_CLIP_OPCODES, SupportLevel.APPROXIMATED)
      registerGroup(entries, UNSUPPORTED_OPCODES, SupportLevel.UNSUPPORTED)
      val sorted = LinkedHashMap<Int, SupportLevel>(entries.size)
      for (opcode in entries.keys.sorted()) {
        sorted[opcode] = entries.getValue(opcode)
      }
      return Collections.unmodifiableMap(sorted)
    }

    private fun registerGroup(
      target: MutableMap<Int, SupportLevel>,
      opcodes: IntArray,
      level: SupportLevel,
    ) {
      for (opcode in opcodes) {
        val previous = target.put(opcode, level)
        check(previous == null) {
          "Duplicate opcode classification for $opcode (previous=$previous, new=$level)"
        }
      }
    }
  }
}
