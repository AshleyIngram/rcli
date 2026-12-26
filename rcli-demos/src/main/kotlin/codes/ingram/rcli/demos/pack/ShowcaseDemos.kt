package codes.ingram.rcli.demos.pack

import androidx.compose.remote.core.RemoteContext.FLOAT_CONTINUOUS_SEC
import androidx.compose.remote.core.operations.TextFromFloat.PAD_PRE_NONE
import androidx.compose.remote.core.operations.layout.managers.FlowLayout
import androidx.compose.remote.core.operations.layout.modifiers.ShapeType
import androidx.compose.remote.core.operations.utilities.AnimatedFloatExpression as Op
import androidx.compose.remote.creation.RemoteComposeContext
import androidx.compose.remote.creation.actions.HostAction
import codes.ingram.rcli.demos.catalog.DemoNode.Category
import codes.ingram.rcli.demos.pack.DemoDocumentBuilder.build

/** Demo Pack 2 — Showcase composite dashboard demos. */
internal object ShowcaseDemos {
  val TELEMETRY_LIGHT_BG = 0xFFF8FAFC.toInt()
  const val TELEMETRY_DARK_BG = BG_CANVAS

  private val COVER_PNG =
    encodeArgbPng(32, 32) { x, y ->
      val d = (x * 2 - 31) * (x * 2 - 31) + (y * 2 - 21) * (y * 2 - 21)
      when {
        d <= 110 -> if (y % 2 == 0) AMBER else ROSE
        y < 18 -> if (y < 8) 0xFF1E1B4B.toInt() else 0xFF4C1D95.toInt()
        else -> if ((x + y) % 2 == 0) CYAN else VIOLET
      }
    }

  fun category(): Category {
    val i1 = "showcase-telemetry-card"
    val i2 = "showcase-media-player"
    val d1 = entry(i1, "Telemetry Deck", "Themed live deck.", "showcase,theme", ::telemetry)
    val d2 = entry(i2, "Media Player", "Cover & transport.", "showcase,media", ::media)
    return Category("showcase", "Showcase", "Composite multi-widget dashboards.", listOf(d1, d2))
  }

  private fun telemetry() =
    build("Telemetry Deck") {
      val bg = demoThemedColor(TELEMETRY_LIGHT_BG, TELEMETRY_DARK_BG)
      val cardBg = demoThemedColor(0xFFE2E8F0.toInt(), BG_CARD)
      val brd = demoThemedColor(0xFF64748B.toInt(), CYAN)
      val fg = demoThemedColor(0xFF0F172A.toInt(), FG_PRIMARY)
      val (mNan, a1, a2) = toggleInt("telemetry_mode")
      val mLbl = textLookup(addStringList("Mode: LIVE", "Mode: PEAK"), mNan)
      val cpu =
        floatExpression(66f, FLOAT_CONTINUOUS_SEC, 1.2f, Op.MUL, Op.SIN, 18f, Op.MUL, Op.ADD)
      val cNum = createTextFromFloat(cpu, 2, 0, PAD_PRE_NONE)
      val cpuId = textMerge(textCreateId("CPU: "), cNum, textCreateId("%"))
      root {
        column(mod().fillMaxSize().backgroundId(bg).padding(8, 16, 8, 16)) {
          flow(mod().fillMaxWidth(), FlowLayout.SPACE_BETWEEN, FlowLayout.TOP) {
            text("Telemetry Deck", colorId = fg.toInt(), fontSize = FONT_PX, fontWeight = 700f)
            val b =
              mod(2501).width(104).height(16).background(0xFF0284C7.toInt()).padding(8, 0, 8, 0)
            cBox(b.focusable(2501).onClick(a1, a2)) { dynText(mLbl, 88, 0xFFFFFFFF.toInt()) }
          }
          gap()
          telemetryBody(cardBg, brd, fg, cpu, cpuId)
        }
      }
    }

  private fun media() =
    build("Media Player") {
      val coverId = writer.addBitmap(32, 32, COVER_PNG)
      val (pNan, a1, a2) = toggleInt("media_toggle")
      val stId = textLookup(addStringList("Paused ", "Playing"), pNan)
      val btnId = textLookup(addStringList("[ Play ] ", "[ Pause ]"), pNan)
      page("Media Player", "Half-block art + transport controls") {
        gap()
        row(mod().fillMaxWidth().verticalWeight(1f)) {
          box(mod().horizontalWeight(1f).fillMaxHeight().card(VIOLET)) {
            clipCanvas(full = true) { w, h -> drawBitmap(coverId, 0f, 0f, w, h, "Album cover") }
          }
          column(mod().horizontalWeight(2f).fillMaxHeight().card(CYAN)) {
            demoText("Synthwave #04", FG_PRIMARY, bold = true)
            dynText(stId, 80, AMBER)
            demoText("01:42 / 03:58", FG_MUTED)
          }
        }
        gap()
        row(mod().fillMaxWidth().height(48)) {
          actionBtn(2511, "[ Prev ]", CYAN, HostAction("media_prev"))
          val pMod = mod(2512).horizontalWeight(1f).fillMaxHeight().card(EMERALD).focusable(2512)
          cBox(pMod.onClick(a1, a2)) { dynText(btnId, 80, EMERALD) }
          actionBtn(2513, "[ Next ]", CYAN, HostAction("media_next"))
        }
      }
    }
}

private fun RemoteComposeContext.telemetryBody(
  bg: Short,
  brd: Short,
  fg: Short,
  cpu: Float,
  cId: Int,
) {
  fun pMod() =
    mod()
      .horizontalWeight(1f)
      .fillMaxHeight()
      .backgroundId(bg)
      .dynamicBorder(1f, 8f, brd, ShapeType.ROUNDED_RECTANGLE)
      .padding(8, 16, 8, 16)
  row(mod().fillMaxWidth().verticalWeight(1f)) {
    column(pMod()) {
      text("CPU Gauge", colorId = fg.toInt(), fontSize = FONT_PX, fontWeight = 700f)
      clipCanvas { w, h ->
        val g = cxCyR(w, h, 0.42f)
        paint(0xFF475569.toInt())
        drawCircle(g.first, g.second, g.third)
        paint(EMERALD)
        arc(g, g.third, -90f, mul(cpu, 3.6f))
      }
      dynText(cId, 80, EMERALD)
    }
    column(pMod()) {
      text("Throughput", colorId = fg.toInt(), fontSize = FONT_PX, fontWeight = 700f)
      clipCanvas { w, h -> drawWave(w, h, 16f, CYAN) }
    }
  }
}
