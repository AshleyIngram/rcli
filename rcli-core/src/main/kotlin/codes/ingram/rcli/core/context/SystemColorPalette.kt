package codes.ingram.rcli.core.context

/**
 * Resolves system/platform theme color tokens referenced by RemoteCompose `ColorTheme` operations
 * (by group name + index) and `NamedVariable` color tokens (by `"color.<name>"`).
 */
public interface SystemColorPalette {
  /**
   * Resolves a color in [groupName] at [index], or returns `null` if this palette does not define
   * that group or index.
   */
  public fun resolveGroupColor(groupName: String?, index: Short): Int?

  /**
   * Resolves a named color variable (for example `"color.holo_blue_bright"` or
   * `"color.system_primary_dark"`), or returns `null` if not defined by this palette.
   */
  public fun resolveNamedColor(name: String): Int?

  public companion object {
    /** Empty palette that leaves all document fallbacks and color constants untouched. */
    public val NONE: SystemColorPalette =
      object : SystemColorPalette {
        override fun resolveGroupColor(groupName: String?, index: Short): Int? = null

        override fun resolveNamedColor(name: String): Int? = null
      }

    /**
     * Built-in Android & Material 3 baseline palette covering all 196 `android.R.color.*` tokens
     * (group `"android"`, indices `0..195`, and `"color.<lowercase_name>"` named variables).
     */
    public val ANDROID_MATERIAL: SystemColorPalette = AndroidMaterialColorPalette
  }
}

private const val ANDROID_GROUP_NAME = "android"
private const val COLOR_NAME_PREFIX = "color."

private data class PaletteEntry(val name: String, val argb: Int)

/**
 * Material 3 baseline & Android Holo ARGB values for all 196 `Rc.AndroidColors` indices (`0..195`).
 */
internal object AndroidMaterialColorPalette : SystemColorPalette {
  private val ENTRIES: List<PaletteEntry> =
    listOf(
      // 0..13: Classic Android & Holo
      entry("background_dark", 0xFF000000),
      entry("background_light", 0xFFFFFFFF),
      entry("black", 0xFF000000),
      entry("darker_gray", 0xFFAAAAAA),
      entry("holo_blue_bright", 0xFF00DDFF),
      entry("holo_blue_dark", 0xFF0099CC),
      entry("holo_blue_light", 0xFF33B5E5),
      entry("holo_green_dark", 0xFF669900),
      entry("holo_green_light", 0xFF99CC00),
      entry("holo_orange_dark", 0xFFFF8800),
      entry("holo_orange_light", 0xFFFFBB33),
      entry("holo_purple", 0xFFAA66CC),
      entry("holo_red_dark", 0xFFCC0000),
      entry("holo_red_light", 0xFFFF4444),
      // 14..26: system_accent1 (Material 3 Primary tonal palette)
      entry("system_accent1_0", 0xFFFFFFFF),
      entry("system_accent1_10", 0xFFFAF8FF),
      entry("system_accent1_100", 0xFFEADDFF),
      entry("system_accent1_1000", 0xFF000000),
      entry("system_accent1_200", 0xFFD0BCFF),
      entry("system_accent1_300", 0xFFB69DF8),
      entry("system_accent1_400", 0xFF9A82DB),
      entry("system_accent1_50", 0xFFF6EDFF),
      entry("system_accent1_500", 0xFF7F67BE),
      entry("system_accent1_600", 0xFF6750A4),
      entry("system_accent1_700", 0xFF4F378B),
      entry("system_accent1_800", 0xFF381E72),
      entry("system_accent1_900", 0xFF21005D),
      // 27..39: system_accent2 (Material 3 Secondary tonal palette)
      entry("system_accent2_0", 0xFFFFFFFF),
      entry("system_accent2_10", 0xFFFAF8FF),
      entry("system_accent2_100", 0xFFE8DEF8),
      entry("system_accent2_1000", 0xFF000000),
      entry("system_accent2_200", 0xFFCCC2DC),
      entry("system_accent2_300", 0xFFB0A7C0),
      entry("system_accent2_400", 0xFF958DA5),
      entry("system_accent2_50", 0xFFF6EDFF),
      entry("system_accent2_500", 0xFF7A7289),
      entry("system_accent2_600", 0xFF625B71),
      entry("system_accent2_700", 0xFF4A4458),
      entry("system_accent2_800", 0xFF332D41),
      entry("system_accent2_900", 0xFF1D192B),
      // 40..52: system_accent3 (Material 3 Tertiary tonal palette)
      entry("system_accent3_0", 0xFFFFFFFF),
      entry("system_accent3_10", 0xFFFFFBFA),
      entry("system_accent3_100", 0xFFFFD8E4),
      entry("system_accent3_1000", 0xFF000000),
      entry("system_accent3_200", 0xFFEFB8C8),
      entry("system_accent3_300", 0xFFD29DAC),
      entry("system_accent3_400", 0xFFB58392),
      entry("system_accent3_50", 0xFFFFECF1),
      entry("system_accent3_500", 0xFF986977),
      entry("system_accent3_600", 0xFF7D5260),
      entry("system_accent3_700", 0xFF633B48),
      entry("system_accent3_800", 0xFF492532),
      entry("system_accent3_900", 0xFF31111D),
      // 53..60: system_background & system_control
      entry("system_background_dark", 0xFF141218),
      entry("system_background_light", 0xFFFEF7FF),
      entry("system_control_activated_dark", 0xFFD0BCFF),
      entry("system_control_activated_light", 0xFF6750A4),
      entry("system_control_highlight_dark", 0x33FFFFFF),
      entry("system_control_highlight_light", 0x1F000000),
      entry("system_control_normal_dark", 0xFFCAC4D0),
      entry("system_control_normal_light", 0xFF49454F),
      // 61..77: system_error tonal + semantic roles
      entry("system_error_0", 0xFFFFFFFF),
      entry("system_error_10", 0xFFFFFBF9),
      entry("system_error_100", 0xFFF9DEDC),
      entry("system_error_1000", 0xFF000000),
      entry("system_error_200", 0xFFF2B8B5),
      entry("system_error_300", 0xFFEC928E),
      entry("system_error_400", 0xFFE46962),
      entry("system_error_50", 0xFFFCEEEE),
      entry("system_error_500", 0xFFDC362E),
      entry("system_error_600", 0xFFB3261E),
      entry("system_error_700", 0xFF8C1D18),
      entry("system_error_800", 0xFF601410),
      entry("system_error_900", 0xFF410E0B),
      entry("system_error_container_dark", 0xFF8C1D18),
      entry("system_error_container_light", 0xFFF9DEDC),
      entry("system_error_dark", 0xFFF2B8B5),
      entry("system_error_light", 0xFFB3261E),
      // 78..90: system_neutral1
      entry("system_neutral1_0", 0xFFFFFFFF),
      entry("system_neutral1_10", 0xFFFEF7FF),
      entry("system_neutral1_100", 0xFFE6E0E9),
      entry("system_neutral1_1000", 0xFF000000),
      entry("system_neutral1_200", 0xFFCAC5CD),
      entry("system_neutral1_300", 0xFFAEA9B1),
      entry("system_neutral1_400", 0xFF938F96),
      entry("system_neutral1_50", 0xFFF3EDF7),
      entry("system_neutral1_500", 0xFF79767D),
      entry("system_neutral1_600", 0xFF605D64),
      entry("system_neutral1_700", 0xFF48464C),
      entry("system_neutral1_800", 0xFF322F35),
      entry("system_neutral1_900", 0xFF1D1B20),
      // 91..103: system_neutral2
      entry("system_neutral2_0", 0xFFFFFFFF),
      entry("system_neutral2_10", 0xFFFEF7FF),
      entry("system_neutral2_100", 0xFFE7E0EC),
      entry("system_neutral2_1000", 0xFF000000),
      entry("system_neutral2_200", 0xFFCAC4D0),
      entry("system_neutral2_300", 0xFFAEA9B4),
      entry("system_neutral2_400", 0xFF938F99),
      entry("system_neutral2_50", 0xFFF5EEFA),
      entry("system_neutral2_500", 0xFF79747E),
      entry("system_neutral2_600", 0xFF605D66),
      entry("system_neutral2_700", 0xFF49454F),
      entry("system_neutral2_800", 0xFF322F37),
      entry("system_neutral2_900", 0xFF1D1A22),
      // 104..137: Material 3 on_* and outline roles
      entry("system_on_background_dark", 0xFFE6E0E9),
      entry("system_on_background_light", 0xFF1D1B20),
      entry("system_on_error_container_dark", 0xFFF9DEDC),
      entry("system_on_error_container_light", 0xFF410E0B),
      entry("system_on_error_dark", 0xFF601410),
      entry("system_on_error_light", 0xFFFFFFFF),
      entry("system_on_primary_container_dark", 0xFFEADDFF),
      entry("system_on_primary_container_light", 0xFF21005D),
      entry("system_on_primary_dark", 0xFF381E72),
      entry("system_on_primary_fixed", 0xFF21005D),
      entry("system_on_primary_fixed_variant", 0xFF4F378B),
      entry("system_on_primary_light", 0xFFFFFFFF),
      entry("system_on_secondary_container_dark", 0xFFE8DEF8),
      entry("system_on_secondary_container_light", 0xFF1D192B),
      entry("system_on_secondary_dark", 0xFF332D41),
      entry("system_on_secondary_fixed", 0xFF1D192B),
      entry("system_on_secondary_fixed_variant", 0xFF4A4458),
      entry("system_on_secondary_light", 0xFFFFFFFF),
      entry("system_on_surface_dark", 0xFFE6E0E9),
      entry("system_on_surface_disabled", 0x611D1B20),
      entry("system_on_surface_light", 0xFF1D1B20),
      entry("system_on_surface_variant_dark", 0xFFCAC4D0),
      entry("system_on_surface_variant_light", 0xFF49454F),
      entry("system_on_tertiary_container_dark", 0xFFFFD8E4),
      entry("system_on_tertiary_container_light", 0xFF31111D),
      entry("system_on_tertiary_dark", 0xFF492532),
      entry("system_on_tertiary_fixed", 0xFF31111D),
      entry("system_on_tertiary_fixed_variant", 0xFF633B48),
      entry("system_on_tertiary_light", 0xFFFFFFFF),
      entry("system_outline_dark", 0xFF938F99),
      entry("system_outline_disabled", 0x1F1D1B20),
      entry("system_outline_light", 0xFF79747E),
      entry("system_outline_variant_dark", 0xFF49454F),
      entry("system_outline_variant_light", 0xFFCAC4D0),
      // 138..147: Palette key colors
      entry("system_palette_key_color_neutral_dark", 0xFF79767D),
      entry("system_palette_key_color_neutral_light", 0xFF79767D),
      entry("system_palette_key_color_neutral_variant_dark", 0xFF79747E),
      entry("system_palette_key_color_neutral_variant_light", 0xFF79747E),
      entry("system_palette_key_color_primary_dark", 0xFF6750A4),
      entry("system_palette_key_color_primary_light", 0xFF6750A4),
      entry("system_palette_key_color_secondary_dark", 0xFF625B71),
      entry("system_palette_key_color_secondary_light", 0xFF625B71),
      entry("system_palette_key_color_tertiary_dark", 0xFF7D5260),
      entry("system_palette_key_color_tertiary_light", 0xFF7D5260),
      // 148..159: Primary & secondary semantic roles
      entry("system_primary_container_dark", 0xFF4F378B),
      entry("system_primary_container_light", 0xFFEADDFF),
      entry("system_primary_dark", 0xFFD0BCFF),
      entry("system_primary_fixed", 0xFFEADDFF),
      entry("system_primary_fixed_dim", 0xFFD0BCFF),
      entry("system_primary_light", 0xFF6750A4),
      entry("system_secondary_container_dark", 0xFF4A4458),
      entry("system_secondary_container_light", 0xFFE8DEF8),
      entry("system_secondary_dark", 0xFFCCC2DC),
      entry("system_secondary_fixed", 0xFFE8DEF8),
      entry("system_secondary_fixed_dim", 0xFFCCC2DC),
      entry("system_secondary_light", 0xFF625B71),
      // 160..178: Surface roles
      entry("system_surface_bright_dark", 0xFF3B383E),
      entry("system_surface_bright_light", 0xFFFEF7FF),
      entry("system_surface_container_dark", 0xFF211F26),
      entry("system_surface_container_high_dark", 0xFF2B2930),
      entry("system_surface_container_high_light", 0xFFECE6F0),
      entry("system_surface_container_highest_dark", 0xFF36343B),
      entry("system_surface_container_highest_light", 0xFFE6E0E9),
      entry("system_surface_container_light", 0xFFF3EDF7),
      entry("system_surface_container_low_dark", 0xFF1D1B20),
      entry("system_surface_container_low_light", 0xFFF7F2FA),
      entry("system_surface_container_lowest_dark", 0xFF0F0D13),
      entry("system_surface_container_lowest_light", 0xFFFFFFFF),
      entry("system_surface_dark", 0xFF141218),
      entry("system_surface_dim_dark", 0xFF141218),
      entry("system_surface_dim_light", 0xFFDED8E1),
      entry("system_surface_disabled", 0x1F1D1B20),
      entry("system_surface_light", 0xFFFEF7FF),
      entry("system_surface_variant_dark", 0xFF49454F),
      entry("system_surface_variant_light", 0xFFE7E0EC),
      // 179..184: Tertiary roles
      entry("system_tertiary_container_dark", 0xFF633B48),
      entry("system_tertiary_container_light", 0xFFFFD8E4),
      entry("system_tertiary_dark", 0xFFEFB8C8),
      entry("system_tertiary_fixed", 0xFFFFD8E4),
      entry("system_tertiary_fixed_dim", 0xFFEFB8C8),
      entry("system_tertiary_light", 0xFF7D5260),
      // 185..195: Inverse text & tab indicator
      entry("system_text_hint_inverse_dark", 0xFF605D64),
      entry("system_text_hint_inverse_light", 0xFFAEA9B1),
      entry("system_text_primary_inverse_dark", 0xFF1D1B20),
      entry("system_text_primary_inverse_disable_only_dark", 0xFF1D1B20),
      entry("system_text_primary_inverse_disable_only_light", 0xFFE6E0E9),
      entry("system_text_primary_inverse_light", 0xFFE6E0E9),
      entry("system_text_secondary_and_tertiary_inverse_dark", 0xFF49454F),
      entry("system_text_secondary_and_tertiary_inverse_disabled_dark", 0x6149454F),
      entry("system_text_secondary_and_tertiary_inverse_disabled_light", 0x61CAC4D0),
      entry("system_text_secondary_and_tertiary_inverse_light", 0xFFCAC4D0),
      entry("tab_indicator_text", 0xFF808080),
    )

  private val BY_NAME: Map<String, Int> =
    HashMap<String, Int>(ENTRIES.size * 2).apply {
      for (entry in ENTRIES) {
        put(COLOR_NAME_PREFIX + entry.name, entry.argb)
      }
    }

  override fun resolveGroupColor(groupName: String?, index: Short): Int? {
    if (groupName != ANDROID_GROUP_NAME) return null
    val idx = index.toInt()
    return if (idx in ENTRIES.indices) ENTRIES[idx].argb else null
  }

  override fun resolveNamedColor(name: String): Int? = BY_NAME[name]

  private fun entry(name: String, argb: Long): PaletteEntry = PaletteEntry(name, argb.toInt())
}
