package codes.ingram.rcli.demos.pack

import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.creation.RemoteComposeContext
import codes.ingram.rcli.demos.catalog.DemoNode.Category
import codes.ingram.rcli.demos.pack.DemoDocumentBuilder.build
import kotlin.math.abs

private const val BITMAP_SIZE = 32
private const val TRANSPARENT = 0x00000000
private const val RAMP_STEPS = 8

/** Demo Pack 2a — Bitmaps & Color category. */
internal object BitmapsDemos {
  const val LINEAR_GRAD_ID = 2201
  const val RADIAL_GRAD_ID = 2202
  const val SWEEP_GRAD_ID = 2203
  const val SPECTRUM_BMP_ID = 2204
  const val EMBLEM_BMP_ID = 2205
  const val TINT_CYAN_ID = 2206
  const val TINT_AMBER_ID = 2207
  const val TINT_ROSE_ID = 2208
  const val OVERLAY_CANVAS_ID = 2209

  private val SPECTRUM_PNG: ByteArray by lazy {
    encodeArgbPng(BITMAP_SIZE, BITMAP_SIZE) { x, y ->
      (0xFF shl 24) or ((x * 8) shl 16) or ((y * 8) shl 8) or ((62 - x - y) * 4)
    }
  }

  private val EMBLEM_PNG: ByteArray by lazy {
    encodeArgbPng(BITMAP_SIZE, BITMAP_SIZE) { x, y ->
      val manhattanDistance = abs(x * 2 - 31) + abs(y * 2 - 31)
      when {
        manhattanDistance > 35 -> TRANSPARENT
        manhattanDistance <= 10 -> AMBER
        manhattanDistance <= 22 -> if ((x + y) % 2 == 0) CYAN else EMERALD
        else -> if (y < 16) ROSE else VIOLET
      }
    }
  }

  private val BADGE_MASK_PNG: ByteArray by lazy {
    encodeArgbPng(BITMAP_SIZE, BITMAP_SIZE) { x, y ->
      val dx = abs(x * 2 - 31)
      val dy = abs(y * 2 - 31)
      val diamond = dx + dy <= 28
      val hole = dx + dy <= 10
      if (diamond && !hole) 0xFFFFFFFF.toInt() else TRANSPARENT
    }
  }

  fun category(): Category {
    val gradientsEntry =
      entry(
        "bitmaps-gradients-and-color",
        "Gradients & Color",
        "Color expression ramps & linear/radial/sweep shader panels.",
        "bitmaps,color",
        ::gradients,
      )
    val bitmapsEntry =
      entry(
        "bitmaps-half-block-rgb",
        "Half-Block Bitmaps",
        "Embedded RGB & ARGB PNG pixel art via unicode half-blocks.",
        "bitmaps,png",
        ::bitmaps,
      )
    val tintAndOverlaysEntry =
      entry(
        "bitmaps-tint-and-overlays",
        "Tinted Icons & Overlays",
        "SRC_IN ColorFilter icon tinting & translucent overlays over gradients.",
        "bitmaps,tint,alpha",
        ::tintAndOverlays,
      )
    val agslShaderEntry =
      entry(
        "bitmaps-agsl-shader",
        "AGSL Runtime Shader",
        "Live animated AGSL plasma shader via ShaderData (Kitty/Skiko).",
        "bitmaps,shader,agsl",
        ::agslShaderDocument,
      )
    val offscreenTextureEntry =
      entry(
        "bitmaps-offscreen-texture",
        "Offscreen & TextureShader",
        "Procedural drawOnBitmap tile stamped and tiled via TextureShader.",
        "bitmaps,offscreen,texture",
        ::offscreenAndTextureDocument,
      )
    return Category(
      id = "bitmaps",
      title = "Bitmaps & Color",
      description = "Gradients, shaders, offscreen bitmaps & color.",
      children =
        listOf(
          gradientsEntry,
          bitmapsEntry,
          tintAndOverlaysEntry,
          agslShaderEntry,
          offscreenTextureEntry,
        ),
    )
  }

  private fun gradients(): ByteArray =
    build("Gradients & Color") {
      page("Gradients & Color", "Color expressions & shader panels") {
        gap()
        demoText("Interpolated Color Ramp (Cyan -> Rose)", FG_MUTED)
        row(mod().fillMaxWidth().height(32)) {
          for (step in 0 until RAMP_STEPS) {
            val colorId = addColorExpression(CYAN, ROSE, step / (RAMP_STEPS - 1).toFloat())
            box(mod().horizontalWeight(1f).fillMaxHeight().backgroundId(colorId)) {}
          }
        }
        gap()
        gradientRow()
      }
    }

  private fun bitmaps(): ByteArray =
    build("Half-Block Bitmaps") {
      val spectrumId = writer.addBitmap(BITMAP_SIZE, BITMAP_SIZE, SPECTRUM_PNG)
      val emblemId = writer.addBitmap(BITMAP_SIZE, BITMAP_SIZE, EMBLEM_PNG)
      page("Half-Block Bitmaps", "Embedded PNGs via unicode half-blocks") {
        gap()
        row(mod().fillMaxWidth().verticalWeight(1f)) {
          cardCanvas("RGB Spectrum", CYAN, SPECTRUM_BMP_ID) { width, height ->
            drawBitmap(spectrumId, 0f, 0f, width, height, "RGB spectrum")
          }
          cardCanvas("ARGB Emblem", ROSE, EMBLEM_BMP_ID) { width, height ->
            drawBitmap(emblemId, 0f, 0f, width, height, "Pixel emblem")
          }
        }
      }
    }

  private fun tintAndOverlays(): ByteArray =
    build("Tinted Icons & Overlays") {
      val badgeId = writer.addBitmap(BITMAP_SIZE, BITMAP_SIZE, BADGE_MASK_PNG)
      page("Tinted Icons & Overlays", "SRC_IN ColorFilter tinting & alpha-blended cards") {
        gap()
        tintedBadgeRow(badgeId)
        gap()
        column(mod().fillMaxWidth().verticalWeight(1f).card(EMERALD)) {
          demoText("Translucent Overlays", EMERALD, bold = true)
          clipCanvas(OVERLAY_CANVAS_ID) { width, height -> drawTranslucentOverlay(width, height) }
        }
      }
    }
}

private fun RemoteComposeContext.gradientRow() =
  row(mod().fillMaxWidth().verticalWeight(1f)) {
    cardCanvas("Linear", CYAN, BitmapsDemos.LINEAR_GRAD_ID) { width, height ->
      val linearColors = intArrayOf(CYAN, VIOLET, ROSE)
      writer.rcPaint
        .setStyle(PaintBundle.STYLE_FILL)
        .setLinearGradient(0f, 0f, width, height, linearColors, null, 0)
        .commit()
      drawRect(0f, 0f, width, height)
    }
    cardCanvas("Radial", AMBER, BitmapsDemos.RADIAL_GRAD_ID) { width, height ->
      val (centerX, centerY, radius) = circleGeometry(width, height, radiusScale = 0.46f)
      val radialColors = intArrayOf(AMBER, ROSE, BG_CANVAS)
      writer.rcPaint
        .setStyle(PaintBundle.STYLE_FILL)
        .setRadialGradient(centerX, centerY, radius, radialColors, null, 0)
        .commit()
      drawCircle(centerX, centerY, radius)
    }
    cardCanvas("Sweep", EMERALD, BitmapsDemos.SWEEP_GRAD_ID) { width, height ->
      val sweepColors = intArrayOf(EMERALD, CYAN, VIOLET, AMBER)
      writer.rcPaint
        .setStyle(PaintBundle.STYLE_FILL)
        .setSweepGradient(multiply(width, 0.5f), multiply(height, 0.5f), sweepColors, null)
        .commit()
      drawRect(0f, 0f, width, height)
    }
  }

private fun RemoteComposeContext.tintedBadgeRow(badgeId: Int) =
  row(mod().fillMaxWidth().verticalWeight(1f)) {
    tintedBadgeCard("Cyan Tint", CYAN, BitmapsDemos.TINT_CYAN_ID, badgeId)
    tintedBadgeCard("Amber Tint", AMBER, BitmapsDemos.TINT_AMBER_ID, badgeId)
    tintedBadgeCard("Rose Tint", ROSE, BitmapsDemos.TINT_ROSE_ID, badgeId)
  }

private fun RemoteComposeContext.tintedBadgeCard(
  title: String,
  tint: Int,
  canvasId: Int,
  badgeId: Int,
) =
  cardCanvas(title, tint, canvasId) { width, height ->
    writer.rcPaint.setPorterDuffColorFilter(tint, PaintBundle.BLEND_MODE_SRC_IN).commit()
    drawBitmap(badgeId, 0f, 0f, width, height, title)
    writer.rcPaint.clearColorFilter().commit()
  }

private const val OVERLAY_SLATE = 0x660F172A
private const val OVERLAY_EMERALD = 0x7734D399

private fun RemoteComposeContext.drawTranslucentOverlay(width: Float, height: Float) {
  val backdropColors = intArrayOf(CYAN, VIOLET, ROSE)
  writer.rcPaint
    .setStyle(PaintBundle.STYLE_FILL)
    .setLinearGradient(0f, 0f, width, 0f, backdropColors, null, 0)
    .commit()
  drawRect(0f, 0f, width, height)

  writer.rcPaint
    .setStyle(PaintBundle.STYLE_FILL_AND_STROKE)
    .setShader(0)
    .setColor(OVERLAY_SLATE)
    .commit()
  drawRect(
    multiply(width, 0.08f),
    multiply(height, 0.16f),
    multiply(width, 0.56f),
    multiply(height, 0.84f),
  )

  writer.rcPaint.setColor(OVERLAY_EMERALD).commit()
  drawRect(
    multiply(width, 0.44f),
    multiply(height, 0.24f),
    multiply(width, 0.92f),
    multiply(height, 0.90f),
  )
}
