package codes.ingram.rcli.demos.pack

import androidx.compose.remote.core.operations.paint.PaintBundle.STYLE_FILL
import androidx.compose.remote.creation.RemoteComposeContext
import codes.ingram.rcli.demos.catalog.DemoNode.Category
import codes.ingram.rcli.demos.pack.DemoDocumentBuilder.build
import kotlin.math.abs

/** Demo Pack 2 — Bitmaps & Color category. */
internal object BitmapsDemos {
  const val LINEAR_GRAD_ID = 2201
  const val RADIAL_GRAD_ID = 2202
  const val SWEEP_GRAD_ID = 2203
  const val SPECTRUM_BMP_ID = 2204
  const val EMBLEM_BMP_ID = 2205

  private val SPECTRUM_PNG =
    encodeArgbPng(32, 32) { x, y ->
      (0xFF shl 24) or ((x * 8) shl 16) or ((y * 8) shl 8) or ((62 - x - y) * 4)
    }

  private val EMBLEM_PNG =
    encodeArgbPng(32, 32) { x, y ->
      val d = abs(x * 2 - 31) + abs(y * 2 - 31)
      when {
        d > 35 -> 0x00000000
        d <= 10 -> AMBER
        d <= 22 -> if ((x + y) % 2 == 0) CYAN else EMERALD
        else -> if (y < 16) ROSE else VIOLET
      }
    }

  fun category(): Category {
    val i1 = "bitmaps-gradients-and-color"
    val i2 = "bitmaps-half-block-rgb"
    val d1 = entry(i1, "Gradients & Color", "Ramps & shaders.", "bitmaps,color", ::gradients)
    val d2 = entry(i2, "Half-Block Bitmaps", "PNG pixel art.", "bitmaps,png", ::bitmaps)
    return Category("bitmaps", "Bitmaps & Color", "Gradients, ramps & RGB bitmaps.", listOf(d1, d2))
  }

  private fun gradients() =
    build("Gradients & Color") {
      page("Gradients & Color", "Color expressions & shader panels") {
        gap()
        demoText("Interpolated Color Ramp (Cyan -> Rose)", FG_MUTED)
        row(mod().fillMaxWidth().height(32)) {
          for (i in 0 until 8) {
            val cId = addColorExpression(CYAN, ROSE, i / 7f)
            box(mod().horizontalWeight(1f).fillMaxHeight().backgroundId(cId)) {}
          }
        }
        gap()
        gradientRow()
      }
    }

  private fun bitmaps() =
    build("Half-Block Bitmaps") {
      val sId = writer.addBitmap(32, 32, SPECTRUM_PNG)
      val eId = writer.addBitmap(32, 32, EMBLEM_PNG)
      page("Half-Block Bitmaps", "Embedded PNGs via unicode half-blocks") {
        gap()
        row(mod().fillMaxWidth().verticalWeight(1f)) {
          cardCanvas("RGB Spectrum", CYAN, SPECTRUM_BMP_ID) { w, h ->
            drawBitmap(sId, 0f, 0f, w, h, "RGB spectrum")
          }
          cardCanvas("ARGB Emblem", ROSE, EMBLEM_BMP_ID) { w, h ->
            drawBitmap(eId, 0f, 0f, w, h, "Pixel emblem")
          }
        }
      }
    }
}

private fun RemoteComposeContext.gradientRow() =
  row(mod().fillMaxWidth().verticalWeight(1f)) {
    cardCanvas("Linear", CYAN, BitmapsDemos.LINEAR_GRAD_ID) { w, h ->
      val cs = intArrayOf(CYAN, VIOLET, ROSE)
      writer.rcPaint.setStyle(STYLE_FILL).setLinearGradient(0f, 0f, w, h, cs, null, 0).commit()
      drawRect(0f, 0f, w, h)
    }
    cardCanvas("Radial", AMBER, BitmapsDemos.RADIAL_GRAD_ID) { w, h ->
      val (cx, cy, r) = cxCyR(w, h, 0.46f)
      val cs = intArrayOf(AMBER, ROSE, BG_CANVAS)
      writer.rcPaint.setStyle(STYLE_FILL).setRadialGradient(cx, cy, r, cs, null, 0).commit()
      drawCircle(cx, cy, r)
    }
    cardCanvas("Sweep", EMERALD, BitmapsDemos.SWEEP_GRAD_ID) { w, h ->
      val cs = intArrayOf(EMERALD, CYAN, VIOLET, AMBER)
      writer.rcPaint
        .setStyle(STYLE_FILL)
        .setSweepGradient(mul(w, 0.5f), mul(h, 0.5f), cs, null)
        .commit()
      drawRect(0f, 0f, w, h)
    }
  }
