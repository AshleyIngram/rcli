package codes.ingram.rcli.kitty

import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RemoteContext
import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.ProfileCapabilities
import codes.ingram.rcli.core.profile.SupportLevel
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import codes.ingram.rcli.kitty.paint.KittyHybridPaintContext
import java.util.Collections

/**
 * Kitty Hybrid [TerminalProfile] (`id = "kitty"`).
 *
 * Combines native terminal text cells (with optional Kitty OSC 66 variable text sizing) and
 * Skiko-rasterized Kitty Graphics Protocol (`APC G`) layers via [KittyHybridPaintContext]. Declares
 * an explicit [SupportLevel] for all 184 wire operations registered in
 * `Operations.getAllKnownOperations(CoreDocument.getDocumentApiLevel())`:
 * - [SupportLevel.SUPPORTED] (165): All 113 baseline [StandardTerminalProfile] core/layout opcodes
 *   plus 52 upgraded visual/text/vector/bitmap/clip/transform/mesh/font/layer/offscreen/shader
 *   opcodes.
 * - [SupportLevel.APPROXIMATED] (3): `TEXT_MEASURE`, `ATTRIBUTE_TEXT`, and `DRAW_TEXT_ON_CIRCLE`
 *   (native monospace approximation unless Skiko fallback is forced or custom font bytes are bound;
 *   `DRAW_TEXT_ON_CIRCLE` currently ignores `alignment` and `placement`).
 * - [SupportLevel.UNSUPPORTED] (16): Custom views, 2D mesh matrices, audio/sound, haptics, and
 *   experimental 3D / vector-expression opcodes.
 */
data class KittyTerminalProfile(
  val ansiLevel: AnsiLevel = AnsiLevel.TRUECOLOR,
  val variableTextSizing: Boolean = true,
  val allowFractionalTextSizing: Boolean = true,
  val synchronizedOutput: Boolean = true,
  val extendedUnderlines: Boolean = true,
  val themeEvents: Boolean = true,
  val extendedKeyboard: Boolean = true,
) : TerminalProfile {
  override val id: String = PROFILE_ID

  override val capabilities: ProfileCapabilities =
    ProfileCapabilities(
      ansiLevel = ansiLevel,
      synchronizedOutput = synchronizedOutput,
      themeEvents = themeEvents,
      inlineGraphics = true,
      extendedKeyboard = extendedKeyboard,
      variableTextSizing = variableTextSizing,
      extendedUnderlines = extendedUnderlines,
    )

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
    KittyHybridPaintContext(
      context = context,
      metrics = metrics,
      surface = surface,
      variableTextSizing = variableTextSizing,
      allowFractionalTextSizing = allowFractionalTextSizing,
    )

  companion object {
    /** Stable profile identifier for CLI flags, conformance reports, and IPC negotiation. */
    const val PROFILE_ID: String = "kitty"

    /**
     * 52 opcodes upgraded to [SupportLevel.SUPPORTED] over [StandardTerminalProfile]: 18 vector &
     * bitmap, 8 transform & clip, 11 shapes/borders/rounded clips/path text/bitmap fonts, 5 text
     * rendering, and 10 Skiko-exclusive (`UNSUPPORTED` -> `SUPPORTED`).
     */
    private val UPGRADED_TO_SUPPORTED_OPCODES: IntArray =
      intArrayOf(
        // 18 Vector & Bitmap (APPROXIMATED -> SUPPORTED)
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
        // 8 Transform & Clip (APPROXIMATED -> SUPPORTED)
        Operations.CLIP_RECT,
        Operations.MODIFIER_CLIP_RECT,
        Operations.MATRIX_SCALE,
        Operations.MATRIX_TRANSLATE,
        Operations.MATRIX_SKEW,
        Operations.MATRIX_ROTATE,
        Operations.MATRIX_SAVE,
        Operations.MATRIX_RESTORE,
        // 11 Shapes, Borders, Rounded Clips, Path Text & Bitmap Fonts
        Operations.DRAW_RECT,
        Operations.DRAW_ROUND_RECT,
        Operations.MODIFIER_ROUNDED_CLIP_RECT,
        Operations.MODIFIER_BACKGROUND,
        Operations.MODIFIER_BORDER,
        Operations.MODIFIER_RIPPLE,
        Operations.DRAW_TEXT_ON_PATH,
        Operations.DATA_BITMAP_FONT,
        Operations.DRAW_BITMAP_FONT_TEXT_RUN,
        Operations.BITMAP_TEXT_MEASURE,
        Operations.DRAW_BITMAP_TEXT_ANCHORED,
        // 5 Text rendering (APPROXIMATED -> SUPPORTED)
        Operations.DRAW_TEXT_RUN,
        Operations.DRAW_TEXT_ANCHOR,
        Operations.LAYOUT_TEXT,
        Operations.CORE_TEXT,
        Operations.TEXT_STYLE,
        // 10 Skiko-exclusive upgrades (UNSUPPORTED -> SUPPORTED)
        Operations.CLIP_PATH,
        Operations.MODIFIER_CLIP_PATH,
        Operations.ADD_MESH_2D,
        Operations.DRAW_MESH_2D,
        Operations.MATRIX_FROM_PATH,
        Operations.DATA_FONT,
        Operations.DATA_SHADER,
        Operations.MODIFIER_GRAPHICS_LAYER,
        Operations.DRAW_BITMAP_FONT_TEXT_RUN_ON_PATH,
        Operations.DRAW_TO_BITMAP,
      )

    private val CLASSIFIED_OPCODES: Map<Int, SupportLevel> = buildClassifiedOpcodes()

    private fun buildClassifiedOpcodes(): Map<Int, SupportLevel> {
      val baseline = StandardTerminalProfile().classifiedOpcodes
      val entries = LinkedHashMap<Int, SupportLevel>(baseline)
      val seenUpgrades = HashSet<Int>(UPGRADED_TO_SUPPORTED_OPCODES.size)
      for (opcode in UPGRADED_TO_SUPPORTED_OPCODES) {
        check(seenUpgrades.add(opcode)) { "Duplicate Kitty opcode upgrade for $opcode" }
        val previous = checkNotNull(entries[opcode]) { "Unknown opcode $opcode not in baseline" }
        check(previous != SupportLevel.SUPPORTED) {
          "Opcode $opcode is already SUPPORTED in baseline"
        }
        entries[opcode] = SupportLevel.SUPPORTED
      }
      val sorted = LinkedHashMap<Int, SupportLevel>(entries.size)
      for (opcode in entries.keys.sorted()) {
        sorted[opcode] = entries.getValue(opcode)
      }
      return Collections.unmodifiableMap(sorted)
    }
  }
}
