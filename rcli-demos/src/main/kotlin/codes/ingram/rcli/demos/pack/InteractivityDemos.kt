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
private const val COUNTER_DIGITS: Short = 4
private const val COUNTER_LIMIT = 9999L

private data class FocusTile(val id: Int, val bgId: Short, val borderId: Short, val labelId: Int)

/** Demo Pack 2b — Interactivity & Forms category. */
internal object InteractivityDemos {
  const val FOCUS_TILE_BASE_ID = 2410
  const val FOCUS_ACTIVE_BG = 0xFF0E7490.toInt()
  const val FOCUS_IDLE_BORDER = 0xFF475569.toInt()
  const val TEXT_INPUT_ID = 2420

  fun category(): Category =
    Category(
      id = "interactivity",
      title = "Interactivity & Forms",
      description = "Interactive buttons, 2D focus & text input.",
      children =
        listOf(
          entry(
            "interactivity-counter-buttons",
            "Counter Buttons",
            "Live counter with -/+/Reset buttons & host action events.",
            "interactive,counter",
            ::counter,
          ),
          entry(
            "interactivity-focus-grid",
            "2D Focus Grid",
            "2x2 focusable tiles driven by Tab, Shift+Tab & arrow keys.",
            "focus",
            ::focusGrid,
          ),
          entry(
            "interactivity-text-input",
            "TextInput Form",
            "Single-line text input with live echo & submit action.",
            "form",
            ::textForm,
          ),
          entry(
            "interactivity-pointer-pad",
            "Precision Pointer Pad",
            "2D click & drag reticle with live SGR-Pixels (?1016h) readout.",
            "interactive,pointer,mouse",
            ::pointerPadDocument,
          ),
        ),
    )

  private fun counter(): ByteArray =
    build("Counter Buttons") {
      val countLong = addInteger(0)
      val countId = Utils.idFromLong(countLong).toInt()
      val numId =
        createTextFromFloat(Utils.asNan(countId), COUNTER_DIGITS, 0, TextFromFloat.PAD_PRE_NONE)
      // Trailing pad reserves Frame-0 length for "-9999" (4 chars longer than "0") so growth
      // never truncates; the readout fills the card width so the padded string never clips.
      val readoutId = textMerge(textCreateId("Count: "), numId, textCreateId("    "))
      fun stepButton(id: Int, label: String, color: Int, op: Long, action: String) {
        // Clamp to the readout's digit capacity: 10000 would render as "0000".
        val stepped =
          integerExpression(
            countLong,
            1L,
            op,
            -COUNTER_LIMIT,
            RemoteComposeWriter.L_MAX,
            COUNTER_LIMIT,
            RemoteComposeWriter.L_MIN,
          )
        val change = ValueIntegerExpressionChange(countLong, stepped)
        val host = HostAction(action, HostNamedActionOperation.INT_TYPE, countId)
        actionButton(id, label, color, change, host)
      }
      page("Counter Buttons", "Buttons + HostAction events") {
        val cardMod = mod().fillMaxWidth().height(48).card(CYAN)
        cBox(cardMod) { dynamicText(readoutId, CYAN, centered = true) }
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
      // maxLength counts code points; supplementary characters (e.g. emoji) take 2 UTF-16 units,
      // so pad for the worst case to keep the Frame-0 text range from splitting a surrogate pair.
      val livePad = textCreateId(" ".repeat(MAX_INPUT_LENGTH * 2))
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
