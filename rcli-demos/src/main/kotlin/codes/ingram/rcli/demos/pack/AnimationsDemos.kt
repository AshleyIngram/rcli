package codes.ingram.rcli.demos.pack

import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.TextFromFloat
import androidx.compose.remote.core.operations.TouchExpression
import androidx.compose.remote.core.operations.layout.managers.FlowLayout
import androidx.compose.remote.core.operations.utilities.AnimatedFloatExpression
import codes.ingram.rcli.demos.catalog.DemoNode.Category
import codes.ingram.rcli.demos.pack.DemoDocumentBuilder.build

private const val TRACK_COLOR = 0xFF334155.toInt()

/** Demo Pack 2b — Animations & Expressions category. */
internal object AnimationsDemos {
  const val SCRUB_CANVAS_ID = 2301

  fun category(): Category =
    Category(
      id = "animations",
      title = "Animations & Expressions",
      description = "Time-driven animation & touch expressions.",
      children =
        listOf(
          entry(
            "animations-clock-and-wave",
            "Live Clock & Wave",
            "Live HH:MM:SS clock, elapsed timer & dual Braille waves.",
            "animation,clock",
            ::clockWave,
          ),
          entry(
            "animations-touch-scrub",
            "Touch Scrubber",
            "Drag-to-scrub progress track driven by TouchExpression.",
            "touch",
            ::touchScrub,
          ),
        ),
    )

  private fun clockWave(): ByteArray =
    build("Live Clock & Wave") {
      val modOp = AnimatedFloatExpression.MOD
      fun twoDigits(value: Float) = createTextFromFloat(value, 2, 0, TextFromFloat.PAD_PRE_ZERO)
      val colonId = textCreateId(":")
      val hourId = twoDigits(RemoteContext.FLOAT_TIME_IN_HR)
      val minId = twoDigits(floatExpression(RemoteContext.FLOAT_TIME_IN_MIN, 60f, modOp))
      val secId = twoDigits(floatExpression(RemoteContext.FLOAT_TIME_IN_SEC, 60f, modOp))
      val clockId = textMerge(hourId, colonId, minId, colonId, secId)
      // PAD_AFTER_ZERO includes PAD_PRE_SPACE (0), keeping 5-digit width stable on Frame 1.
      val elapsedNumId =
        createTextFromFloat(animationTime().toFloat(), 5, 1, TextFromFloat.PAD_AFTER_ZERO)
      val elapsedId = textMerge(textCreateId("t="), elapsedNumId, textCreateId("s"))
      page("Live Clock & Wave", "Live clock + dual Braille wave") {
        flow(mod().fillMaxWidth(), FlowLayout.SPACE_BETWEEN, FlowLayout.TOP) {
          dynamicText(clockId, CYAN, widthPx = 80)
          dynamicText(elapsedId, AMBER, widthPx = 104, bold = false)
        }
        column(mod().fillMaxWidth().verticalWeight(1f).card(CYAN)) {
          clipCanvas { width, height ->
            paint(TRACK_COLOR)
            drawLine(0f, multiply(height, 0.5f), width, multiply(height, 0.5f))
            paint(CYAN)
            drawAnimatedWave(width, height, 24, AnimatedFloatExpression.SIN)
            paint(AMBER)
            drawAnimatedWave(width, height, 18, AnimatedFloatExpression.COS)
          }
        }
      }
    }

  private fun touchScrub(): ByteArray =
    build("Touch Scrubber") {
      page("Touch Scrubber", "Drag horizontally to scrub") {
        var scrubPercent = 35f
        column(mod().fillMaxWidth().verticalWeight(1f).card(CYAN)) {
          clipCanvas(SCRUB_CANVAS_ID) { width, height ->
            val mul = AnimatedFloatExpression.MUL
            scrubPercent =
              writer.addTouch(
                35f,
                0f,
                100f,
                0,
                0f,
                TouchExpression.STOP_INSTANTLY,
                floatArrayOf(),
                floatArrayOf(),
                RemoteContext.FLOAT_TOUCH_POS_X,
                100f,
                mul,
                width,
                1f,
                AnimatedFloatExpression.MAX,
                AnimatedFloatExpression.DIV,
              )
            val fillX = floatExpression(scrubPercent, 0.01f, mul, width, mul)
            val barTop = multiply(height, 0.30f)
            val barBottom = multiply(height, 0.70f)
            paint(TRACK_COLOR, filled = true)
            drawRect(0f, barTop, width, barBottom)
            paint(EMERALD, filled = true)
            drawRect(0f, barTop, fillX, barBottom)
            paint(AMBER, filled = true)
            drawCircle(fillX, multiply(height, 0.50f), 8f)
          }
        }
        val percentId = createTextFromFloat(scrubPercent, 3, 0, TextFromFloat.PAD_PRE_SPACE)
        val readoutId = textMerge(textCreateId("Scrub: "), percentId, textCreateId("%"))
        flow(mod().fillMaxWidth(), FlowLayout.SPACE_BETWEEN, FlowLayout.TOP) {
          dynamicText(readoutId, EMERALD, widthPx = 112)
          demoText("Drag track", FG_MUTED)
        }
      }
    }
}
