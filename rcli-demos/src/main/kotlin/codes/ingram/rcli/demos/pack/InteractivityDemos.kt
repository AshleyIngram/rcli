package codes.ingram.rcli.demos.pack

import androidx.compose.remote.core.focus.FocusManager.FOCUSED_FALSE
import androidx.compose.remote.core.operations.TextFromFloat.PAD_PRE_NONE
import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.layout.PropertyKeys.FOCUSED
import androidx.compose.remote.core.operations.layout.managers.FlowLayout
import androidx.compose.remote.core.operations.layout.managers.TextInputLayout as Ti
import androidx.compose.remote.core.operations.layout.modifiers.HostNamedActionOperation as Hna
import androidx.compose.remote.core.operations.layout.modifiers.ShapeType
import androidx.compose.remote.creation.RemoteComposeContext
import androidx.compose.remote.creation.RemoteComposeWriter.L_ADD
import androidx.compose.remote.creation.RemoteComposeWriter.L_SUB
import androidx.compose.remote.creation.actions.HostAction
import androidx.compose.remote.creation.actions.ValueIntegerChange
import androidx.compose.remote.creation.actions.ValueIntegerExpressionChange
import codes.ingram.rcli.demos.catalog.DemoNode.Category
import codes.ingram.rcli.demos.pack.DemoDocumentBuilder.build

/** Demo Pack 2 — Interactivity & Forms category. */
internal object InteractivityDemos {
  const val FOCUS_TILE_BASE_ID = 2401
  val FOCUS_ACTIVE_BG = 0xFF0E7490.toInt()
  const val FOCUS_ACTIVE_BORDER = CYAN
  val FOCUS_IDLE_BORDER = 0xFF475569.toInt()
  const val TEXT_INPUT_ID = 2410

  fun category(): Category {
    val i1 = "interactivity-counter-buttons"
    val i2 = "interactivity-focus-grid"
    val i3 = "interactivity-text-input"
    val d1 = entry(i1, "Counter Buttons", "Live counter.", "interactive,counter", ::counter)
    val d2 = entry(i2, "2D Focus Grid", "Tab & arrows.", "interactive,focus", ::focusGrid)
    val d3 = entry(i3, "TextInput Form", "Live text entry.", "interactive,form", ::textInput)
    return Category("interactivity", "Interactivity & Forms", "Forms & focus.", listOf(d1, d2, d3))
  }

  private fun counter() =
    build("Counter Buttons") {
      val cL = addInteger(0)
      val cId = Utils.idFromLong(cL).toInt()
      val num = createTextFromFloat(Utils.asNan(cId), 4, 0, PAD_PRE_NONE)
      val readout = textMerge(textCreateId("Count: "), num)
      page("Counter Buttons", "Live integer state + HostAction events") {
        gap()
        flow(mod().fillMaxWidth().card(CYAN), FlowLayout.SPACE_BETWEEN, FlowLayout.TOP) {
          dynText(readout, 120, CYAN)
          demoText("Click or Tab + Enter", FG_MUTED)
        }
        gap()
        row(mod().fillMaxWidth().height(48)) {
          val aD = ValueIntegerExpressionChange(cL, integerExpression(cL, 1L, L_SUB))
          val aI = ValueIntegerExpressionChange(cL, integerExpression(cL, 1L, L_ADD))
          actionBtn(2421, "[ - ]", ROSE, aD, HostAction("counter_decrement", Hna.INT_TYPE, cId))
          actionBtn(2422, "[ + ]", EMERALD, aI, HostAction("counter_increment", Hna.INT_TYPE, cId))
          actionBtn(
            2423,
            "[ Reset ]",
            AMBER,
            ValueIntegerChange(cId, 0),
            HostAction("counter_reset"),
          )
        }
      }
    }

  private fun focusGrid() =
    build("2D Focus Grid") {
      val st = addTextStyle(FG_PRIMARY, fontSize = FONT_PX, fontWeight = 700f)
      val bgs = ShortArray(4)
      val brds = ShortArray(4)
      val lbls = IntArray(4)
      listOf("Alpha", "Beta", "Gamma", "Delta").forEachIndexed { i, n ->
        val fL = writer.addPropertyBundleLookup(FOCUS_TILE_BASE_ID + i, FOCUSED, FOCUSED_FALSE)
        val f = Utils.asNan(Utils.idFromLong(fL).toInt())
        bgs[i] = addColorExpression(BG_CARD, FOCUS_ACTIVE_BG, f)
        brds[i] = addColorExpression(FOCUS_IDLE_BORDER, FOCUS_ACTIVE_BORDER, f)
        lbls[i] = textMerge(textLookup(addStringList("  ", "▶ "), f), textCreateId(n))
      }
      page("2D Focus Grid", "Tab / Shift+Tab / Arrows + Enter") {
        for (r in 0..1) {
          gap()
          row(mod().fillMaxWidth().verticalWeight(1f)) {
            for (c in 0..1) tile(r * 2 + c, bgs[r * 2 + c], brds[r * 2 + c], lbls[r * 2 + c], st)
          }
        }
      }
    }

  private fun textInput() =
    build("TextInput Form") {
      val fId = textCreateId("")
      val hId = textCreateId("Type text...")
      val liveId = textMerge(textCreateId("Live value: "), fId)
      val inSt = addTextStyle(FG_PRIMARY, fontSize = FONT_PX, fontWeight = 400f)
      page("TextInput Form", "Click field to edit, Enter to commit") {
        gap()
        val m = mod(TEXT_INPUT_ID).fillMaxWidth().height(48).card(CYAN).focusable(TEXT_INPUT_ID)
        val kb = Ti.KEYBOARD_TEXT
        val sl = Ti.FLAG_SINGLE_LINE
        writer.textInputLayout(m, fId, kb, Ti.IME_ACTION_DONE, sl, 24, Ti.FILTER_NONE, hId, 0) {
          text(fId, modifier = mod().fillMaxWidth().height(16), textStyleId = inSt)
        }
        gap()
        dynText(liveId, 240, CYAN)
        gap()
        val act = HostAction("submit_form", Hna.STRING_TYPE, fId)
        val sMod = mod(2411).width(128).height(48).card(EMERALD).focusable(2411).onClick(act)
        cBox(sMod) { demoText("[ Submit ]", EMERALD, bold = true) }
      }
    }
}

private fun RemoteComposeContext.tile(i: Int, bg: Short, brd: Short, lbl: Int, st: Int) {
  val id = InteractivityDemos.FOCUS_TILE_BASE_ID + i
  val b = mod(id).horizontalWeight(1f).fillMaxHeight().backgroundId(bg)
  val m = b.dynamicBorder(1f, 8f, brd, ShapeType.ROUNDED_RECTANGLE).padding(8, 16, 8, 16)
  cBox(m.focusable(id).onClick(HostAction("focus_tile_${i + 1}"))) {
    text(lbl, modifier = mod().width(80).height(16), textStyleId = st)
  }
}
