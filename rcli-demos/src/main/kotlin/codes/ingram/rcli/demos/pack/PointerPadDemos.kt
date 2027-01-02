package codes.ingram.rcli.demos.pack

import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.TextFromFloat
import androidx.compose.remote.core.operations.TouchExpression
import androidx.compose.remote.core.operations.layout.managers.FlowLayout
import androidx.compose.remote.core.operations.utilities.AnimatedFloatExpression
import codes.ingram.rcli.demos.pack.DemoDocumentBuilder.build

internal const val POINTER_PAD_CANVAS_ID = 2430

private const val GRID_COLOR = 0xFF334155.toInt()
private const val MAX_COORD_PX = 4096f

internal fun pointerPadDocument(): ByteArray =
  build("Precision Pointer Pad") {
    page("Precision Pointer Pad", "Click or drag — live SGR-Pixels (?1016h) 2D coordinates") {
      var touchX = 0f
      var touchY = 0f
      column(mod().fillMaxWidth().verticalWeight(1f).card(CYAN)) {
        clipCanvas(POINTER_PAD_CANVAS_ID) { width, height ->
          val centerX = multiply(width, 0.5f)
          val centerY = multiply(height, 0.5f)
          val maxX = floatExpression(width, MAX_COORD_PX, AnimatedFloatExpression.MIN)
          val maxY = floatExpression(height, MAX_COORD_PX, AnimatedFloatExpression.MIN)
          touchX =
            writer.addTouch(
              centerX,
              0f,
              maxX,
              0,
              0f,
              TouchExpression.STOP_INSTANTLY,
              floatArrayOf(),
              floatArrayOf(),
              RemoteContext.FLOAT_TOUCH_POS_X,
            )
          touchY =
            writer.addTouch(
              centerY,
              0f,
              maxY,
              0,
              0f,
              TouchExpression.STOP_INSTANTLY,
              floatArrayOf(),
              floatArrayOf(),
              RemoteContext.FLOAT_TOUCH_POS_Y,
            )
          paint(GRID_COLOR)
          drawLine(0f, centerY, width, centerY)
          drawLine(centerX, 0f, centerX, height)
          paint(CYAN)
          drawLine(0f, touchY, width, touchY)
          drawLine(touchX, 0f, touchX, height)
          paint(EMERALD)
          drawCircle(touchX, touchY, 14f)
          paint(AMBER, filled = true)
          drawCircle(touchX, touchY, 4f)
        }
      }
      val xText = createTextFromFloat(touchX, 4, 0, TextFromFloat.PAD_PRE_SPACE)
      val yText = createTextFromFloat(touchY, 4, 0, TextFromFloat.PAD_PRE_SPACE)
      val readoutId =
        textMerge(textCreateId("X:"), xText, textCreateId("px  Y:"), yText, textCreateId("px"))
      flow(mod().fillMaxWidth(), FlowLayout.SPACE_BETWEEN, FlowLayout.TOP) {
        dynamicText(readoutId, EMERALD, widthPx = 176)
        demoText("Drag anywhere in pad", FG_MUTED)
      }
    }
  }
