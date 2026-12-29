package codes.ingram.rcli.kitty.raster

import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.core.paint.TypefaceSpec
import org.jetbrains.skia.Data
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontSlant
import org.jetbrains.skia.FontStyle
import org.jetbrains.skia.Typeface

/**
 * Resolves a [TypefaceSpec] and optional embedded font payload to a Skiko [Typeface] across Linux
 * FontConfig, macOS CoreText, and Windows DirectWrite.
 */
internal object SkikoTypefaceResolver {
  private val SANS_FALLBACKS: List<String> =
    listOf("sans-serif", "Helvetica Neue", "Helvetica", "Arial", "DejaVu Sans")
  private val SERIF_FALLBACKS: List<String> =
    listOf("serif", "Times New Roman", "Georgia", "Times", "DejaVu Serif")
  private val MONO_FALLBACKS: List<String> =
    listOf("monospace", "Menlo", "Courier New", "DejaVu Sans Mono")

  fun resolve(spec: TypefaceSpec, fontBytes: ByteArray?): Typeface {
    if (fontBytes != null && fontBytes.isNotEmpty()) {
      val custom = Data.makeFromBytes(fontBytes).use { FontMgr.default.makeFromData(it) }
      if (custom != null) return custom
    }
    val slant = if (spec.italic) FontSlant.ITALIC else FontSlant.UPRIGHT
    val style = FontStyle.NORMAL.withWeight(spec.weight.coerceIn(0, 1000)).withSlant(slant)
    return familyCandidates(spec).firstNotNullOfOrNull {
      FontMgr.default.matchFamilyStyle(it, style)
    } ?: FontMgr.default.legacyMakeTypeface("", style) ?: Typeface.makeEmpty()
  }

  fun familyCandidates(spec: TypefaceSpec): List<String?> {
    val ordered =
      when (spec) {
        is TypefaceSpec.Named ->
          listOf(spec.familyName) + SANS_FALLBACKS + SERIF_FALLBACKS + MONO_FALLBACKS + listOf(null)
        is TypefaceSpec.Generic ->
          when (spec.family) {
            PaintBundle.FONT_TYPE_SERIF ->
              SERIF_FALLBACKS + SANS_FALLBACKS + MONO_FALLBACKS + listOf(null)
            PaintBundle.FONT_TYPE_MONOSPACE ->
              MONO_FALLBACKS + SANS_FALLBACKS + SERIF_FALLBACKS + listOf(null)
            else -> SANS_FALLBACKS + SERIF_FALLBACKS + MONO_FALLBACKS + listOf(null)
          }
      }
    return ordered.distinct()
  }
}
