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
    return Category(
      id = "bitmaps",
      title = "Bitmaps & Color",
      description = "Gradients, ramps & RGB bitmaps.",
      children = listOf(gradientsEntry, bitmapsEntry),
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
