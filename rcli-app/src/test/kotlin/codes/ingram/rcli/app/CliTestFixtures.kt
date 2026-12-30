package codes.ingram.rcli.app

import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.RcProfiles
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.WireBuffer
import androidx.compose.remote.core.operations.ColorTheme
import androidx.compose.remote.core.operations.DebugMessage
import androidx.compose.remote.core.operations.DrawCircle
import androidx.compose.remote.core.operations.DrawText
import androidx.compose.remote.core.operations.FloatExpression
import androidx.compose.remote.core.operations.Header
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.operations.PaintData
import androidx.compose.remote.core.operations.RootContentDescription
import androidx.compose.remote.core.operations.TextData
import androidx.compose.remote.core.operations.TextFromFloat
import androidx.compose.remote.core.operations.Theme
import androidx.compose.remote.core.operations.layout.ContainerEnd
import androidx.compose.remote.core.operations.layout.LayoutComponentContent
import androidx.compose.remote.core.operations.layout.RootLayoutComponent
import androidx.compose.remote.core.operations.layout.managers.BoxLayout
import androidx.compose.remote.core.operations.layout.modifiers.HeightModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.WidthModifierOperation
import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.core.types.IntegerConstant
import java.nio.file.Files
import java.nio.file.Path

internal const val LIGHT_THEME_ARGB: Int = 0xFF112233.toInt()
internal const val DARK_THEME_ARGB: Int = 0xFFCCDDEE.toInt()

internal fun writeFixtureFile(dir: Path, name: String, bytes: ByteArray): Path =
  Files.write(dir.resolve(name), bytes)

internal fun encodeDocument(build: (WireBuffer) -> Unit): ByteArray {
  val wireBuffer = WireBuffer()
  build(wireBuffer)
  return wireBuffer.buffer.copyOf(wireBuffer.size())
}

internal fun writeV8Header(
  wb: WireBuffer,
  width: Int = 160,
  height: Int = 80,
  profiles: Int = RcProfiles.PROFILE_ANDROIDX,
) {
  wb.start(Operations.HEADER)
  wb.writeInt(76283905)
  wb.writeInt(2)
  wb.writeInt(0)
  wb.writeInt(3)
  writeIntProperty(wb, Header.DOC_WIDTH, width)
  writeIntProperty(wb, Header.DOC_HEIGHT, height)
  writeIntProperty(wb, Header.DOC_PROFILES, profiles)
}

private fun writeIntProperty(wb: WireBuffer, key: Short, value: Int) {
  wb.writeShort(key.toInt())
  wb.writeShort(Int.SIZE_BYTES)
  wb.writeInt(value)
}

/**
 * Encodes a document containing a root layout, named variables, text, and a vector circle so both
 * inspection (`--ops`, `--vars`, `--layout`) and profile comparison (`standard` vs `kitty`) can be
 * exercised deterministically.
 */
internal fun encodeRichSampleDocument(
  title: String = "Hello RCLI",
  description: String = "Sample CLI document",
): ByteArray = encodeDocument { wb ->
  writeV8Header(wb, width = 160, height = 80)
  TextData.apply(wb, 40, description)
  RootContentDescription.apply(wb, 40)
  NamedVariable.apply(wb, 42, NamedVariable.STRING_TYPE, "title")
  TextData.apply(wb, 42, title)
  NamedVariable.apply(wb, 43, NamedVariable.INT_TYPE, "count")
  IntegerConstant.apply(wb, 43, 7)

  val paint =
    PaintBundle().apply {
      setColor(0xFF44AAFF.toInt())
      setTextSize(16f)
    }
  PaintData.apply(wb, paint)
  DrawText.apply(wb, 42, 0, -1, 0, -1, 0f, 16f, false)
  DrawCircle.apply(wb, 48f, 48f, 20f)

  RootLayoutComponent.apply(wb, 1)
  BoxLayout.apply(wb, 2, -1, 0, 0)
  WidthModifierOperation.apply(wb, 0, 80f)
  HeightModifierOperation.apply(wb, 0, 32f)
  LayoutComponentContent.apply(wb, 3)
  ContainerEnd.apply(wb)
  ContainerEnd.apply(wb)
  ContainerEnd.apply(wb)
}

/** Encodes a document that switches rendered label and color based on Light vs Dark theme. */
internal fun encodeThemedDocument(): ByteArray = encodeDocument { wb ->
  writeV8Header(wb, width = 160, height = 80)
  TextData.apply(wb, 40, "LIGHT")
  TextData.apply(wb, 41, "DARK")
  TextData.apply(wb, 42, "accent")
  NamedVariable.apply(wb, 43, NamedVariable.COLOR_TYPE, "accent")
  ColorTheme.apply(wb, 43, 42, 0, 0, LIGHT_THEME_ARGB, DARK_THEME_ARGB)

  val paint =
    PaintBundle().apply {
      setColorId(43)
      setTextSize(16f)
    }
  PaintData.apply(wb, paint)

  Theme.apply(wb, Theme.LIGHT)
  DrawText.apply(wb, 40, 0, -1, 0, -1, 0f, 16f, false)
  Theme.apply(wb, Theme.DARK)
  DrawText.apply(wb, 41, 0, -1, 0, -1, 0f, 16f, false)
  Theme.apply(wb, Theme.UNSPECIFIED)
}

/** Encodes a document that draws the current animation time (in seconds) as text. */
internal fun encodeTimedTextDocument(): ByteArray =
  encodeTimeTextDocument(RemoteContext.FLOAT_ANIMATION_TIME)

/** Encodes a document that draws the running time as text, so it asks to be drawn all the time. */
internal fun encodeRunningTextDocument(): ByteArray =
  encodeTimeTextDocument(RemoteContext.FLOAT_CONTINUOUS_SEC)

/** Encodes a document that draws the clock's seconds as text, so it changes once a second. */
internal fun encodeSecondsTextDocument(): ByteArray =
  encodeTimeTextDocument(RemoteContext.FLOAT_TIME_IN_SEC)

private fun encodeTimeTextDocument(timeVariable: Float): ByteArray = encodeDocument { wb ->
  writeV8Header(wb, width = 160, height = 40)
  FloatExpression.apply(wb, 50, floatArrayOf(timeVariable), null)
  TextFromFloat.apply(
    wb,
    51,
    androidx.compose.remote.core.operations.Utils.asNan(50),
    2.toShort(),
    1.toShort(),
    0,
  )
  val paint = PaintBundle().apply { setTextSize(16f) }
  PaintData.apply(wb, paint)
  DrawText.apply(wb, 51, 0, -1, 0, -1, 0f, 16f, false)
}

/** Encodes a document that makes upstream print a debug message whenever it is applied. */
internal fun encodeDebugMessageDocument(): ByteArray = encodeDocument { wb ->
  writeV8Header(wb, width = 160, height = 40)
  TextData.apply(wb, 40, "noisy")
  DebugMessage.apply(wb, 40, 1f, 0)
}
