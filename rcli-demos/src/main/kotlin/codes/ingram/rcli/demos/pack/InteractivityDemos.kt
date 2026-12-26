package codes.ingram.rcli.demos.pack

import androidx.compose.remote.core.operations.TextFromFloat
import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.layout.managers.TextInputLayout
import androidx.compose.remote.core.operations.layout.modifiers.HostNamedActionOperation
import androidx.compose.remote.creation.RemoteComposeWriter
import androidx.compose.remote.creation.actions.HostAction
import androidx.compose.remote.creation.actions.ValueIntegerChange
import androidx.compose.remote.creation.actions.ValueIntegerExpressionChange
import codes.ingram.rcli.demos.catalog.DemoNode.Category
import codes.ingram.rcli.demos.pack.DemoDocumentBuilder.build

private const val MAX_INPUT_LENGTH = 24

private data class FocusTile(val id: Int, val bgId: Short, val borderId: Short, val labelId: Int)

/** Demo Pack 2b — Interactivity & Forms category. */
internal object InteractivityDemos {
  const val FOCUS_TILE_BASE_ID = 2410
  const val FOCUS_ACTIVE_BG = 0xFF0E7490.toInt()
  const val FOCUS_IDLE_BORDER = 0xFF475569.toInt()
  const val TEXT_INPUT_ID = 2420

  fun category(): Category {
    val idA = "interactivity-counter-buttons"
    val counter = entry(idA, "Counter Buttons", "Live counter.", "interactive,counter", ::counter)
    val focus = entry("interactivity-focus-grid", "2D Focus Grid", "Focus.", "focus", ::focusGrid)
    val form = entry("interactivity-text-input", "TextInput Form", "Form.", "form", ::textForm)
    val demos = listOf(counter, focus, form)
    return Category("interactivity", "Interactivity & Forms", "Buttons, focus & input.", demos)
  }

  private fun counter(): ByteArray =
    build("Counter Buttons") {
      val countLong = addInteger(0)
      val countId = Utils.idFromLong(countLong).toInt()
      val numId = createTextFromFloat(Utils.asNan(countId), 4, 0, TextFromFloat.PAD_PRE_NONE)
      val readoutId = textMerge(textCreateId("Count: "), numId, textCreateId("    "))
      fun stepButton(id: Int, label: String, color: Int, op: Long, action: String) {
        val change = ValueIntegerExpressionChange(countLong, integerExpression(countLong, 1L, op))
        val host = HostAction(action, HostNamedActionOperation.INT_TYPE, countId)
        actionButton(id, label, color, change, host)
      }
      page("Counter Buttons", "Buttons + HostAction events") {
        val cardMod = mod().fillMaxWidth().height(48).card(CYAN)
        cBox(cardMod) { dynamicText(readoutId, CYAN, 112, centered = true) }
        row(mod().fillMaxWidth().height(48)) {
          stepButton(2401, "[ - ]", ROSE, RemoteComposeWriter.L_SUB, "counter_decrement")
          stepButton(2402, "[ + ]", EMERALD, RemoteComposeWriter.L_ADD, "counter_increment")
          val reset = ValueIntegerChange(countId, 0)
          actionButton(2403, "[ Reset ]", AMBER, reset, HostAction("counter_reset"))
        }
      }
    }

  private fun focusGrid(): ByteArray =
    build("2D Focus Grid") {
      val prefixList = addStringList("  ", "▶ ")
      val tiles =
        listOf("Alpha", "Beta", "Gamma", "Delta").mapIndexed { index, name ->
          val tileId = FOCUS_TILE_BASE_ID + index
          val focusFloat = focusState(tileId)
          val bgId = addColorExpression(BG_CARD, FOCUS_ACTIVE_BG, focusFloat)
          val borderId = addColorExpression(FOCUS_IDLE_BORDER, CYAN, focusFloat)
          val labelId = textMerge(textLookup(prefixList, focusFloat), textCreateId(name))
          FocusTile(tileId, bgId, borderId, labelId)
        }
      page("2D Focus Grid", "Tab & arrows move 2D focus") {
        for (pair in tiles.chunked(2)) {
          row(mod().fillMaxWidth().verticalWeight(1f)) {
            for (tile in pair) {
              val click = HostAction("focus_tile_${tile.id - FOCUS_TILE_BASE_ID + 1}")
              val boxMod = dynamicCard(tile.bgId, tile.borderId, tile.id).focusable(tile.id)
              cBox(boxMod.onClick(click)) { dynamicText(tile.labelId, FG_PRIMARY, centered = true) }
            }
          }
        }
      }
    }

  private fun textForm(): ByteArray =
    build("TextInput Form") {
      val fieldId = textCreateId("")
      val hintId = textCreateId("Type text...")
      val livePad = textCreateId(" ".repeat(MAX_INPUT_LENGTH))
      val liveEchoId = textMerge(textCreateId("Live value: "), fieldId, livePad)
      val submitAction = HostAction("submit_form", HostNamedActionOperation.STRING_TYPE, fieldId)
      page("TextInput Form", "Live editing + submit action") {
        val id = TEXT_INPUT_ID
        val inputMod = mod(id).fillMaxWidth().height(48).card(CYAN).focusable(id)
        writer.textInputLayout(
          inputMod,
          fieldId,
          TextInputLayout.KEYBOARD_TEXT,
          TextInputLayout.IME_ACTION_DONE,
          TextInputLayout.FLAG_SINGLE_LINE,
          MAX_INPUT_LENGTH,
          TextInputLayout.FILTER_NONE,
          hintId,
          TextInputLayout.CONTENT_TYPE_NONE,
        ) {
          dynamicText(fieldId, FG_PRIMARY, bold = false)
        }
        dynamicText(liveEchoId, CYAN, bold = false)
        val submitMod = mod(2421).fillMaxWidth().height(48).card(EMERALD).focusable(2421)
        cBox(submitMod.onClick(submitAction)) { demoText("[ Submit ]", EMERALD, bold = true) }
      }
    }
}
