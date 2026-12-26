package codes.ingram.rcli.demos.pack

import androidx.compose.remote.core.RemoteContext as Rc
import androidx.compose.remote.core.operations.TextFromFloat as Tf
import androidx.compose.remote.core.operations.TouchExpression
import androidx.compose.remote.core.operations.layout.managers.FlowLayout
import androidx.compose.remote.core.operations.utilities.AnimatedFloatExpression as Op
import androidx.compose.remote.creation.RemoteComposeContext
import codes.ingram.rcli.demos.catalog.DemoNode.Category
import codes.ingram.rcli.demos.pack.DemoDocumentBuilder.build

/** Demo Pack 2 — Animations & Expressions category. */
internal object AnimationsDemos {
  const val SCRUB_CANVAS_ID = 2301

  fun category(): Category {
    val i1 = "animations-clock-and-wave"
    val i2 = "animations-touch-scrub"
    val d1 = entry(i1, "Live Clock & Wave", "Clock & wave.", "animation,clock", ::clockWave)
    val d2 = entry(i2, "Touch Scrubber", "Drag scrubber.", "animation,touch", ::touchScrub)
    return Category("animations", "Animations & Expressions", "Clock & scrub.", listOf(d1, d2))
  }

  private fun clockWave() =
    build("Live Clock & Wave") {
      val z = Tf.PAD_PRE_ZERO
      val hr = createTextFromFloat(Rc.FLOAT_TIME_IN_HR, 2, 0, z)
      val mn = createTextFromFloat(floatExpression(Rc.FLOAT_TIME_IN_MIN, 60f, Op.MOD), 2, 0, z)
      val sc = createTextFromFloat(floatExpression(Rc.FLOAT_TIME_IN_SEC, 60f, Op.MOD), 2, 0, z)
      val col = textCreateId(":")
      val clockId = textMerge(hr, col, mn, col, sc)
      val el =
        createTextFromFloat(animationTime().toFloat(), 3, 1, Tf.PAD_PRE_NONE or Tf.PAD_AFTER_ZERO)
      val elId = textMerge(textCreateId("t="), el, textCreateId("s"))
      page("Live Clock & Wave", "UTC time + continuous dual Braille wave") {
        gap()
        flow(mod().fillMaxWidth(), FlowLayout.SPACE_BETWEEN, FlowLayout.TOP) {
          dynText(clockId, 80, CYAN)
          dynText(elId, 88, AMBER, bold = false)
        }
        gap()
        column(mod().fillMaxWidth().verticalWeight(1f).card(CYAN)) {
          clipCanvas(full = true) { w, h ->
            drawWave(w, h, 24f, CYAN)
            drawWave(w, h, 24f, AMBER, Op.COS)
          }
        }
      }
    }

  private fun touchScrub() =
    build("Touch Scrubber") {
      page("Touch Scrubber", "Drag horizontally across the bar") {
        gap()
        var pct = 0f
        box(mod().fillMaxWidth().height(96).card(CYAN)) {
          clipCanvas(SCRUB_CANVAS_ID, full = true) { w, h -> pct = drawScrub(w, h) }
        }
        gap()
        val pTxt = createTextFromFloat(pct, 3, 0, Tf.PAD_PRE_NONE)
        val lblId = textMerge(textCreateId("Scrub: "), pTxt, textCreateId("%"))
        flow(mod().fillMaxWidth(), FlowLayout.SPACE_BETWEEN, FlowLayout.TOP) {
          dynText(lblId, 112, EMERALD)
          demoText("Drag track left/right", FG_MUTED)
        }
      }
    }
}

private fun RemoteComposeContext.drawScrub(w: Float, h: Float): Float {
  val e = floatArrayOf()
  val st = TouchExpression.STOP_INSTANTLY
  val pct = addTouch(35f, 0f, 100f, 0, 0f, st, e, e, Rc.FLOAT_TOUCH_POS_X, 100f, Op.MUL, w, Op.DIV)
  val fillX = floatExpression(pct, 0.01f, Op.MUL, w, Op.MUL)
  val cy = mul(h, 0.5f)
  val top = floatExpression(cy, 12f, Op.SUB)
  val bot = floatExpression(cy, 12f, Op.ADD)
  paint(0xFF334155.toInt(), fill = true)
  drawRect(0f, top, w, bot)
  paint(EMERALD, fill = true)
  drawRect(0f, top, fillX, bot)
  paint(AMBER, fill = true)
  drawCircle(fillX, cy, 10f)
  return pct
}
