package codes.ingram.rcli.demos.pack

import androidx.compose.remote.core.RemoteContext.FLOAT_CONTINUOUS_SEC
import androidx.compose.remote.core.operations.utilities.AnimatedFloatExpression as Op
import androidx.compose.remote.creation.RemoteComposeContext
import codes.ingram.rcli.demos.catalog.DemoNode.Category
import codes.ingram.rcli.demos.pack.DemoDocumentBuilder.build

/** Demo Pack 2 — Canvas, Paths & Charts category. */
internal object CanvasDemos {
  const val PIE_CANVAS_ID = 2101
  const val RINGS_CANVAS_ID = 2102
  const val SPARK_CANVAS_ID = 2103
  const val BEZIER_CANVAS_ID = 2104

  fun category(): Category {
    val d1 =
      entry("canvas-pie-and-rings", "Pie Chart & Rings", "Sectors.", "canvas,pie", ::pieRings)
    val d2 =
      entry("canvas-sparkline-and-bezier", "Sparkline & Bezier", "Curves.", "canvas", ::spark)
    return Category("canvas", "Canvas, Paths & Charts", "Charts, rings & curves.", listOf(d1, d2))
  }

  private fun pieRings() =
    build("Pie Chart & Rings") {
      page("Pie Chart & Rings", "Braille drawSector pie & drawArc gauges") {
        gap()
        row(mod().fillMaxWidth().verticalWeight(1f)) {
          cardCanvas("Resource Pie", CYAN, PIE_CANVAS_ID, "40% 25% 20% 15%") { w, h ->
            drawPie(w, h)
          }
          cardCanvas("Progress Rings", EMERALD, RINGS_CANVAS_ID, "C:80 M:65 I:45") { w, h ->
            drawRings(w, h)
          }
        }
      }
    }

  private fun spark() =
    build("Sparkline & Bezier") {
      page("Sparkline & Bezier", "Live sparkline + quad/cubic curves") {
        gap()
        column(mod().fillMaxWidth().verticalWeight(1f).card(CYAN)) {
          demoText("Live Sparkline", CYAN, bold = true)
          clipCanvas(SPARK_CANVAS_ID) { w, h -> drawSparkline(w, h) }
        }
        gap()
        column(mod().fillMaxWidth().verticalWeight(1f).card(VIOLET)) {
          demoText("Quad & Cubic Bezier", VIOLET, bold = true)
          clipCanvas(BEZIER_CANVAS_ID) { w, h -> drawBeziers(w, h) }
        }
      }
    }
}

private fun RemoteComposeContext.drawPie(w: Float, h: Float) {
  val g = cxCyR(w, h)
  val s = floatArrayOf(-90f, 54f, 144f, 216f)
  val sw = floatArrayOf(144f, 90f, 72f, 54f)
  val cs = intArrayOf(CYAN, EMERALD, AMBER, ROSE)
  for (i in 0..3) {
    paint(cs[i], fill = true)
    arc(g, g.third, s[i], sw[i], sec = true)
  }
}

private fun RemoteComposeContext.drawRings(w: Float, h: Float) {
  val g = cxCyR(w, h)
  paint(0xFF334155.toInt())
  drawCircle(g.first, g.second, g.third)
  val sc = floatArrayOf(0.96f, 0.70f, 0.44f)
  val sw = floatArrayOf(288f, 234f, 162f)
  val cs = intArrayOf(CYAN, EMERALD, AMBER)
  for (i in 0..2) {
    paint(cs[i])
    arc(g, mul(g.third, sc[i]), -90f, sw[i])
  }
}

private fun RemoteComposeContext.drawSparkline(w: Float, h: Float) {
  val mid = mul(h, 0.5f)
  paint(0xFF334155.toInt())
  drawLine(0f, mid, w, mid)
  var id = -1
  var lx = 0f
  var ly = mid
  for (i in 0 until 10) {
    lx = mul(w, (i + 0.5f) / 10f)
    val ph = floatExpression(FLOAT_CONTINUOUS_SEC, 1.5f, Op.MUL, i * 0.65f, Op.ADD)
    ly = floatExpression(mid, ph, Op.SIN, h, 0.36f, Op.MUL, Op.MUL, Op.ADD)
    if (i == 0) id = pathCreate(lx, ly) else pathAppendLineTo(id, lx, ly)
  }
  paint(CYAN)
  drawPath(id)
  paint(AMBER, fill = true)
  drawCircle(lx, ly, 6f)
}

private fun RemoteComposeContext.drawBeziers(w: Float, h: Float) {
  val x0 = mul(w, 0.05f)
  val x1 = mul(w, 0.95f)
  val yL = mul(h, 0.80f)
  val q = pathCreate(x0, yL)
  pathAppendQuadTo(q, mul(w, 0.5f), mul(h, 0.05f), x1, yL)
  paint(EMERALD)
  drawPath(q)
  val c1x = mul(w, 0.35f)
  val c1y = mul(h, 0.95f)
  val c2x = mul(w, 0.65f)
  val c2y = mul(h, 0.05f)
  val cu = pathCreate(x0, mul(h, 0.2f))
  writer.pathAppendCubicTo(cu, c1x, c1y, c2x, c2y, x1, yL)
  paint(VIOLET)
  drawPath(cu)
  paint(ROSE, fill = true)
  drawCircle(x0, yL, 4f)
  drawCircle(x1, yL, 4f)
}
