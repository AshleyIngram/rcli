package codes.ingram.rcli.app

import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.RcProfiles
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.WireBuffer
import androidx.compose.remote.core.operations.ColorTheme
import androidx.compose.remote.core.operations.DrawCircle
import androidx.compose.remote.core.operations.DrawLine
import androidx.compose.remote.core.operations.DrawRect
import androidx.compose.remote.core.operations.DrawText
import androidx.compose.remote.core.operations.FloatExpression
import androidx.compose.remote.core.operations.Header
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.operations.PaintData
import androidx.compose.remote.core.operations.RootContentDescription
import androidx.compose.remote.core.operations.TextData
import androidx.compose.remote.core.operations.TextFromFloat
import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.layout.ClickModifierOperation
import androidx.compose.remote.core.operations.layout.ContainerEnd
import androidx.compose.remote.core.operations.layout.LayoutComponentContent
import androidx.compose.remote.core.operations.layout.PropertyBundleModifierOperation
import androidx.compose.remote.core.operations.layout.RootLayoutComponent
import androidx.compose.remote.core.operations.layout.managers.BoxLayout
import androidx.compose.remote.core.operations.layout.managers.ColumnLayout
import androidx.compose.remote.core.operations.layout.modifiers.HeightModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.HostActionOperation
import androidx.compose.remote.core.operations.layout.modifiers.WidthModifierOperation
import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.core.operations.utilities.AnimatedFloatExpression

/** Built-in sample RemoteCompose documents for `rcli demo <dashboard|form|chart>`. */
internal object DemoDocuments {
  const val ACTION_SUBMIT_FORM: Int = 101
  const val ACTION_RESET_FORM: Int = 102

  fun build(demoName: String): ByteArray =
    when (demoName.lowercase()) {
      "dashboard" -> buildDashboard()
      "form" -> buildForm()
      "chart" -> buildChart()
      else -> throw IllegalArgumentException("Unknown demo '$demoName'")
    }

  private fun buildDashboard(): ByteArray = encodeDemo { wb ->
    writeHeader(wb, width = 320, height = 160)
    TextData.apply(wb, 40, "RCLI Live Dashboard")
    RootContentDescription.apply(wb, 40)
    NamedVariable.apply(wb, 41, NamedVariable.STRING_TYPE, "status")
    TextData.apply(wb, 41, "STATUS: HEALTHY")
    NamedVariable.apply(wb, 42, NamedVariable.FLOAT_TYPE, "cpu")
    FloatExpression.apply(wb, 42, floatArrayOf(42.5f), null)
    TextFromFloat.apply(wb, 43, Utils.asNan(42), 3.toShort(), 1.toShort(), 0)
    TextData.apply(wb, 44, "accent")
    NamedVariable.apply(wb, 45, NamedVariable.COLOR_TYPE, "accent")
    ColorTheme.apply(wb, 45, 44, 0, 0, 0xFF0055AA.toInt(), 0xFF55CCFF.toInt())

    val accentPaint =
      PaintBundle().apply {
        setColorId(45)
        setTextSize(16f)
      }
    PaintData.apply(wb, accentPaint)
    DrawText.apply(wb, 40, 0, -1, 0, -1, 0f, 16f, false)
    DrawText.apply(wb, 41, 0, -1, 0, -1, 0f, 48f, false)
    DrawText.apply(wb, 43, 0, -1, 0, -1, 0f, 80f, false)
    DrawRect.apply(wb, 0f, 96f, 200f, 128f)
  }

  private fun buildForm(): ByteArray = encodeDemo { wb ->
    writeHeader(wb, width = 320, height = 160)
    TextData.apply(wb, 40, "RCLI Interactive Form")
    RootContentDescription.apply(wb, 40)
    NamedVariable.apply(wb, 41, NamedVariable.STRING_TYPE, "formStatus")
    TextData.apply(wb, 41, "Tab to focus, Enter to submit")

    val paint =
      PaintBundle().apply {
        setColor(0xFF88DDFF.toInt())
        setTextSize(16f)
      }
    PaintData.apply(wb, paint)
    DrawText.apply(wb, 40, 0, -1, 0, -1, 0f, 16f, false)
    DrawText.apply(wb, 41, 0, -1, 0, -1, 0f, 48f, false)

    RootLayoutComponent.apply(wb, 1)
    ColumnLayout.apply(wb, 2, -1, 0, 0, 0f)
    LayoutComponentContent.apply(wb, 3)

    addFocusableActionBox(wb, id = 10, bundleId = 100, actionId = ACTION_SUBMIT_FORM)
    addFocusableActionBox(wb, id = 20, bundleId = 200, actionId = ACTION_RESET_FORM)

    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)
  }

  private fun buildChart(): ByteArray = encodeDemo { wb ->
    writeHeader(wb, width = 320, height = 160)
    TextData.apply(wb, 40, "RCLI Animated Chart")
    RootContentDescription.apply(wb, 40)
    FloatExpression.apply(
      wb,
      50,
      floatArrayOf(
        RemoteContext.FLOAT_ANIMATION_TIME,
        AnimatedFloatExpression.SIN,
        24f,
        AnimatedFloatExpression.MUL,
        80f,
        AnimatedFloatExpression.ADD,
      ),
      null,
    )
    TextFromFloat.apply(wb, 51, Utils.asNan(50), 3.toShort(), 1.toShort(), 0)

    val paint =
      PaintBundle().apply {
        setColor(0xFF66EE99.toInt())
        setTextSize(16f)
      }
    PaintData.apply(wb, paint)
    DrawText.apply(wb, 40, 0, -1, 0, -1, 0f, 16f, false)
    DrawText.apply(wb, 51, 0, -1, 0, -1, 0f, 48f, false)
    DrawLine.apply(wb, 8f, 128f, 240f, 128f)
    DrawCircle.apply(wb, 120f, Utils.asNan(50), 16f)
  }

  private fun addFocusableActionBox(wb: WireBuffer, id: Int, bundleId: Int, actionId: Int) {
    BoxLayout.apply(wb, id, -1, 0, 0)
    WidthModifierOperation.apply(wb, 0, 120f)
    HeightModifierOperation.apply(wb, 0, 32f)
    PropertyBundleModifierOperation.apply(wb, bundleId, -1, intArrayOf(1, 34), intArrayOf(0, 1))
    ClickModifierOperation.apply(wb)
    HostActionOperation.apply(wb, actionId)
    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)
  }

  private fun encodeDemo(build: (WireBuffer) -> Unit): ByteArray {
    val wb = WireBuffer()
    build(wb)
    return wb.buffer.copyOf(wb.size())
  }

  private fun writeHeader(wb: WireBuffer, width: Int, height: Int) {
    wb.start(Operations.HEADER)
    wb.writeInt(HEADER_V8_MAGIC)
    wb.writeInt(2)
    wb.writeInt(0)
    wb.writeInt(3)
    writeIntProp(wb, Header.DOC_WIDTH, width)
    writeIntProp(wb, Header.DOC_HEIGHT, height)
    writeIntProp(
      wb,
      Header.DOC_PROFILES,
      RcProfiles.PROFILE_ANDROIDX or RcProfiles.PROFILE_EXPERIMENTAL,
    )
  }

  private fun writeIntProp(wb: WireBuffer, key: Short, value: Int) {
    wb.writeShort(key.toInt())
    wb.writeShort(Int.SIZE_BYTES)
    wb.writeInt(value)
  }

  private const val HEADER_V8_MAGIC: Int = 76283905
}
