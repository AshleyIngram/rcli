package codes.ingram.rcli.ansi.paint

import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.paint.PaintState
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.TerminalColor
import kotlin.math.floor
import kotlin.math.roundToInt

/** Resolved bitmap and tile modes ready for per-pixel [PaintState.textureShader] sampling. */
internal class ResolvedTextureShader(
  val bitmap: DecodedBitmap,
  val tileX: Int,
  val tileY: Int,
)

/**
 * Pure-JVM evaluator for [PaintState.textureShader] bitmap fills in local RemoteCompose
 * coordinates.
 *
 * Supports `CLAMP` (0), `REPEAT` (1), `MIRROR` (2), and `DECAL` (3) tile modes, plus
 * [PaintState.alpha] modulation and [PaintState.colorFilter] tinting matching
 * [GradientSampler.sampleEffectiveColor].
 */
internal object TextureShaderSampler {
  private const val TILE_REPEAT = 1
  private const val TILE_MIRROR = 2
  private const val TILE_DECAL = 3
  private const val CHANNEL_MASK = 0xFF
  private const val RGB_MASK = 0x00FFFFFF
  private const val ALPHA_SHIFT = 24

  /**
   * Resolves [paint]'s [PaintState.textureShader] when no [PaintState.gradient] takes precedence
   * and [bitmapLookup] returns a decoded bitmap for `spec.bitmapId`.
   */
  fun resolve(
    paint: PaintState,
    bitmapLookup: (Int) -> DecodedBitmap?,
  ): ResolvedTextureShader? {
    if (paint.gradient != null) return null
    val spec = paint.textureShader ?: return null
    val bitmap = bitmapLookup(spec.bitmapId) ?: return null
    return ResolvedTextureShader(
      bitmap = bitmap,
      tileX = spec.tileX.toInt(),
      tileY = spec.tileY.toInt(),
    )
  }

  /**
   * Samples [resolved] at local coordinates `([localX], [localY])`, applies [PaintState.alpha] and
   * [PaintState.colorFilter], and returns `null` when out of bounds in `DECAL` mode or when the
   * resulting alpha is `0`.
   */
  fun sampleEffectiveColor(
    resolved: ResolvedTextureShader,
    paint: PaintState,
    localX: Double,
    localY: Double,
  ): TerminalColor.Rgb? {
    if (!localX.isFinite() || !localY.isFinite()) return null
    val ix = mapTileCoord(floor(localX), resolved.bitmap.width, resolved.tileX)
    val iy = mapTileCoord(floor(localY), resolved.bitmap.height, resolved.tileY)
    if (ix < 0 || iy < 0) {
      return if (ArgbBlending.affectsWhenSourceTransparent(paint.blendMode)) {
        TerminalColor.Rgb(0)
      } else {
        null
      }
    }
    val rawArgb = resolved.bitmap.getPixel(ix, iy)
    val baseAlpha = ArgbBlending.alpha(rawArgb)
    val modulatedAlpha = (baseAlpha * paint.alpha).roundToInt().coerceIn(0, CHANNEL_MASK)
    val modulated = (modulatedAlpha shl ALPHA_SHIFT) or (rawArgb and RGB_MASK)
    val filtered = paint.colorFilter?.let { ArgbBlending.tint(modulated, it) } ?: modulated
    return when {
      ArgbBlending.alpha(filtered) > 0 -> TerminalColor.Rgb(filtered)
      ArgbBlending.affectsWhenSourceTransparent(paint.blendMode) -> TerminalColor.Rgb(0)
      else -> null
    }
  }

  /**
   * Samples upper (`yTop`) and lower (`yBot`) halves of a terminal cell and builds a half-block
   * (`▀`) or solid space cell blended over [backdrop], or `null` when both halves are transparent.
   */
  @Suppress("LongParameterList")
  fun sampleHalfBlockCell(
    resolved: ResolvedTextureShader,
    paint: PaintState,
    inverse: InverseAffine2D,
    worldX: Double,
    worldYTop: Double,
    worldYBot: Double,
    backdrop: TerminalColor,
    defaultBackdrop: TerminalColor.Rgb? = null,
  ): Cell? {
    val top =
      sampleEffectiveColor(
        resolved = resolved,
        paint = paint,
        localX = inverse.mapLocalX(worldX, worldYTop),
        localY = inverse.mapLocalY(worldX, worldYTop),
      )
    val bot =
      sampleEffectiveColor(
        resolved = resolved,
        paint = paint,
        localX = inverse.mapLocalX(worldX, worldYBot),
        localY = inverse.mapLocalY(worldX, worldYBot),
      )
    if (top == null && bot == null) return null
    val resolvedTop = resolveHalf(top, backdrop, paint.blendMode, defaultBackdrop)
    val resolvedBot = resolveHalf(bot, backdrop, paint.blendMode, defaultBackdrop)
    return when {
      resolvedTop == resolvedBot ->
        Cell(grapheme = " ", fg = TerminalColor.Default, bg = resolvedTop)
      resolvedTop == TerminalColor.Default ->
        Cell(grapheme = LOWER_HALF_BLOCK, fg = resolvedBot, bg = resolvedTop)
      resolvedBot == TerminalColor.Default ->
        Cell(grapheme = UPPER_HALF_BLOCK, fg = resolvedTop, bg = resolvedBot)
      top == null -> Cell(grapheme = LOWER_HALF_BLOCK, fg = resolvedBot, bg = resolvedTop)
      else -> Cell(grapheme = UPPER_HALF_BLOCK, fg = resolvedTop, bg = resolvedBot)
    }
  }

  private fun resolveHalf(
    sample: TerminalColor.Rgb?,
    backdrop: TerminalColor,
    blendMode: Int,
    defaultBackdrop: TerminalColor.Rgb?,
  ): TerminalColor =
    if (sample == null) backdrop else blendWithMode(sample, backdrop, blendMode, defaultBackdrop)

  internal fun mapTileCoord(coord: Double, size: Int, tileMode: Int): Int {
    if (!coord.isFinite() || size <= 0) return -1
    return when (tileMode) {
      TILE_REPEAT -> positiveMod(coord, size.toDouble()).toInt().coerceIn(0, size - 1)
      TILE_MIRROR -> {
        val period = size.toDouble() * 2.0
        val idx = positiveMod(coord, period).toLong()
        if (idx < size) idx.toInt() else (2L * size - 1L - idx).toInt().coerceIn(0, size - 1)
      }
      TILE_DECAL -> if (coord < 0.0 || coord >= size.toDouble()) -1 else coord.toInt()
      else -> coord.coerceIn(0.0, (size - 1).toDouble()).toInt()
    }
  }

  private fun positiveMod(value: Double, modulus: Double): Double {
    val rem = value % modulus
    return if (rem < 0.0) rem + modulus else rem
  }

  private const val UPPER_HALF_BLOCK = "▀"
  private const val LOWER_HALF_BLOCK = "▄"
}
