package codes.ingram.rcli.lib

import androidx.compose.remote.core.operations.ColorTheme
import androidx.compose.remote.core.operations.DataListIds
import androidx.compose.remote.core.operations.DrawText
import androidx.compose.remote.core.operations.FloatConstant
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.operations.PaintData
import androidx.compose.remote.core.operations.TextData
import androidx.compose.remote.core.operations.TextFromFloat
import androidx.compose.remote.core.operations.TextLookupInt
import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.paint.PaintBundle
import androidx.compose.remote.core.types.BooleanConstant
import androidx.compose.remote.core.types.IntegerConstant
import codes.ingram.rcli.ansi.StandardTerminalProfile
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class StreamProtocolTest {
  @Test
  fun serve_fullNdjsonRoundTrip_emitsReadyReportActionsFocusAndFrames() {
    val createdEmitters = mutableListOf<RecordingFrameEmitter>()
    val player =
      RcliPlayer.custom(
        profile = StandardTerminalProfile(),
        emitterFactory =
          FrameEmitterFactory { viewport ->
            RecordingFrameEmitter(viewport).also { createdEmitters.add(it) }
          },
      )
    val protocol =
      StreamProtocol(player = player, initialViewport = EmbeddedViewport.of(columns = 20, rows = 8))
    val docBase64 = Base64.getEncoder().encodeToString(encodeInteractiveActionsDocument())
    val touchDocBase64 = Base64.getEncoder().encodeToString(encodeTouchLifecycleDocument())

    val input =
      ndjsonLines(
        """{"type":"key_event","key":"enter"}""",
        """{"type":"mouse_event","kind":"down","col":1,"row":1}""",
        """{"type":"load_document","dataBase64":"$docBase64"}""",
        """{"type":"key_event","key":"enter"}""",
        """{"type":"key_event","key":"tab"}""",
        """{"type":"key_event","key":"enter"}""",
        """{"type":"key_event","key":"down"}""",
        """{"type":"key_event","key":"char","char":" "}""",
        """{"type":"key_event","key":"escape"}""",
        """{"type":"mouse_event","kind":"down","col":12,"row":0,"button":"left"}""",
        """{"type":"mouse_event","kind":"up","col":12,"row":0,"button":"left"}""",
        """{"type":"load_document","dataBase64":"$touchDocBase64"}""",
        """{"type":"mouse_event","kind":"scroll","col":1,"row":1,"scrollDeltaY":1}""",
        """{"type":"shutdown"}""",
        """{"type":"set_theme","theme":"dark"}""",
      )

    val messages = runSession(protocol, input)

    val ready = messages.first() as StreamOutboundMessage.Ready
    assertThat(ready.profileId).isEqualTo("standard")
    assertThat(ready.columns).isEqualTo(20)
    assertThat(ready.rows).isEqualTo(8)
    assertThat(ready.capabilities.ansiLevel).isEqualTo("truecolor")
    assertThat(ready.capabilities.inlineGraphics).isFalse()

    val reports = messages.filterIsInstance<StreamOutboundMessage.CompatibilityReport>()
    assertThat(reports).hasSize(2)
    assertThat(reports.first().profileId).isEqualTo("standard")
    assertThat(reports.first().apiLevel).isGreaterThan(0)
    assertThat(reports.first().supportedCount).isGreaterThan(0)

    val focusEvents = messages.filterIsInstance<StreamOutboundMessage.FocusChanged>()
    assertThat(focusEvents)
      .containsExactly(
        StreamOutboundMessage.FocusChanged(focusedComponentId = 10),
        StreamOutboundMessage.FocusChanged(focusedComponentId = 20),
        StreamOutboundMessage.FocusChanged(focusedComponentId = null),
      )
      .inOrder()

    val hostActions = messages.filterIsInstance<StreamOutboundMessage.HostAction>()
    assertThat(hostActions)
      .containsExactly(
        StreamOutboundMessage.HostAction(actionId = 101, metadata = ""),
        StreamOutboundMessage.HostAction(actionId = 102, metadata = "metaPayload"),
        StreamOutboundMessage.HostAction(name = "submitAction", value = "77", valueType = "int"),
        StreamOutboundMessage.HostAction(actionId = 201, metadata = ""),
        StreamOutboundMessage.HostAction(actionId = 900, metadata = "clickAreaMeta"),
        StreamOutboundMessage.HostAction(actionId = 501, metadata = ""),
      )
      .inOrder()

    val frames = messages.filterIsInstance<StreamOutboundMessage.Frame>()
    assertThat(frames).isNotEmpty()
    assertThat(frames.all { it.columns == 20 && it.rows == 8 }).isTrue()
    assertThat(messages.filterIsInstance<StreamOutboundMessage.Error>()).isEmpty()
    // Shutdown must stop before trailing set_theme and close the underlying emitter.
    assertThat(createdEmitters).hasSize(1)
    assertThat(createdEmitters.single().closeCount).isEqualTo(1)
  }

  @Test
  fun serve_setVariableAllFiveTypesAndClear_updatesRenderedOutputAndRestoresBaseline() {
    val protocol = StreamProtocol(initialViewport = EmbeddedViewport.of(columns = 32, rows = 8))
    val docBase64 = Base64.getEncoder().encodeToString(encodeFiveVariableDocument())

    val input =
      ndjsonLines(
        """{"type":"load_document","dataBase64":"$docBase64"}""",
        """{"type":"set_variable","name":"title","valueType":"string","stringValue":"UPDATED"}""",
        """{"type":"set_variable","name":"ratio","floatValue":42.8}""",
        """{"type":"set_variable","name":"count","valueType":"int","intValue":2}""",
        """{"type":"set_variable","name":"flag","valueType":"boolean","booleanValue":true}""",
        """{"type":"set_variable","name":"accent","valueType":"color",""" +
          """"colorValue":${0xFF00AAFF.toInt()}}""",
        """{"type":"set_variable","name":"title","clear":true}""",
        """{"type":"set_variable","name":" ","stringValue":"bad"}""",
        """{"type":"set_variable","name":"title"}""",
        """{"type":"set_variable","name":"title","stringValue":"a","intValue":1}""",
        """{"type":"set_variable","name":"title","valueType":"int","stringValue":"wrongType"}""",
        """{"type":"set_variable","name":"title","clear":true,"stringValue":"conflict"}""",
        """{"type":"shutdown"}""",
      )

    val messages = runSession(protocol, input)
    val frames = messages.filterIsInstance<StreamOutboundMessage.Frame>()
    val errors = messages.filterIsInstance<StreamOutboundMessage.Error>()

    // 1 initial load + 6 valid variable mutations (5 sets + 1 clear) = 7 frames.
    assertThat(frames).hasSize(7)
    assertThat(frames[0].wire).contains("INIT")
    assertThat(frames[1].wire).contains("UPDATED")
    // Incremental diff updates " 1.5" -> "42.8", skipping the unchanged '.' cell.
    assertThat(frames[2].wire).contains("42")
    assertThat(frames[2].wire).contains("8")
    assertThat(frames[3].wire).contains("TWO")
    assertThat(frames[4].wire).contains("TRUE")
    assertThat(frames[5].wire).contains("38;2;0;170;255")
    assertThat(frames[6].wire).contains("INIT")

    // 5 negative controls must each report invalid_variable without terminating the session.
    assertThat(errors).hasSize(5)
    assertThat(errors.map { it.code }).containsExactlyElementsIn(List(5) { "invalid_variable" })
  }

  @Test
  fun serve_setThemeAndResize_updatesWireOutputAndViewportDimensions() {
    val protocol = StreamProtocol(initialViewport = EmbeddedViewport.of(columns = 20, rows = 4))
    val docBase64 = Base64.getEncoder().encodeToString(encodeThemedTextDocument())

    val input =
      ndjsonLines(
        """{"type":"set_theme","theme":"light"}""",
        """{"type":"resize","columns":24,"rows":6,"originCol":2,"originRow":0,""" +
          """"inlineMode":true,"cellPixelWidth":8.0,"cellPixelHeight":16.0}""",
        """{"type":"load_document","dataBase64":"$docBase64"}""",
        """{"type":"set_theme","theme":"DARK"}""",
        """{"type":"set_theme","theme":"sepia"}""",
        """{"type":"resize","columns":0,"rows":6}""",
        """{"type":"resize","columns":16,"rows":4,"originRow":2,"inlineMode":true}""",
        """{"type":"resize","columns":16,"rows":4,""" +
          """"originCol":0,"originRow":0,"inlineMode":false}""",
        """{"type":"shutdown"}""",
      )

    val messages = runSession(protocol, input)
    val frames = messages.filterIsInstance<StreamOutboundMessage.Frame>()
    val errors = messages.filterIsInstance<StreamOutboundMessage.Error>()

    assertThat(frames).hasSize(3)
    assertThat(frames[0].columns).isEqualTo(24)
    assertThat(frames[0].rows).isEqualTo(6)
    assertThat(frames[0].wire).contains("LIGHT")
    assertThat(ABSOLUTE_CUP_REGEX.containsMatchIn(frames[0].wire)).isFalse()

    assertThat(frames[1].wire).contains("DARK")
    assertThat(frames[2].columns).isEqualTo(16)
    assertThat(frames[2].rows).isEqualTo(4)

    assertThat(errors.map { it.code })
      .containsExactly("invalid_theme", "invalid_resize", "invalid_resize")
      .inOrder()
  }

  @Test
  fun serve_binaryFramesInterleavedWithNdjson_loadsDocumentsAndHandlesBinaryErrors() {
    val protocol =
      StreamProtocol(
        initialViewport = EmbeddedViewport.of(columns = 24, rows = 6),
        maxFrameBytes = 4096,
      )
    val greetingBytes = encodeGreetingDocument(initialTitle = "BinFirst")
    val interactiveBytes = encodeInteractiveActionsDocument()

    val payload =
      ByteArrayOutputStream().apply {
        StreamProtocol.writeBinaryDocumentFrame(this, greetingBytes)
        write("""{"type":"set_variable","name":"title","stringValue":"ZebraNew"}""".toByteArray())
        write('\n'.code)
        // Negative controls: zero-length and negative-length binary headers keep session alive.
        write("RCLI".toByteArray(Charsets.US_ASCII))
        write(byteArrayOf(0, 0, 0, 0))
        write("RCLI".toByteArray(Charsets.US_ASCII))
        write(byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFC.toByte()))
        // Bad magic lines ("R\n" and "RCLX\n") must fail as invalid_json without blocking.
        write("R\nRCLX\n".toByteArray(Charsets.US_ASCII))
        StreamProtocol.writeBinaryDocumentFrame(this, interactiveBytes)
        write("""{"type":"key_event","key":"tab"}""".toByteArray())
        write('\n'.code)
        write("""{"type":"shutdown"}""".toByteArray())
        write('\n'.code)
      }

    val messages = runSession(protocol, payload.toByteArray())
    val reports = messages.filterIsInstance<StreamOutboundMessage.CompatibilityReport>()
    val frames = messages.filterIsInstance<StreamOutboundMessage.Frame>()
    val errors = messages.filterIsInstance<StreamOutboundMessage.Error>()
    val focusEvents = messages.filterIsInstance<StreamOutboundMessage.FocusChanged>()

    assertThat(reports).hasSize(2)
    assertThat(frames[0].wire).contains("BinFirst")
    assertThat(frames[1].wire).contains("ZebraNew")
    assertThat(focusEvents).containsExactly(StreamOutboundMessage.FocusChanged(10))
    assertThat(errors.map { it.code })
      .containsExactly(
        "invalid_binary_frame",
        "invalid_binary_frame",
        "invalid_json",
        "invalid_json",
      )
      .inOrder()
  }

  @Test
  fun serve_truncatedAndOversizedBinaryFrames_emitsStructuredErrorsWithoutOom() {
    val protocol =
      StreamProtocol(
        initialViewport = EmbeddedViewport.of(columns = 16, rows = 4),
        maxFrameBytes = 64,
      )

    val truncatedHeader = "RCLI\u0000\u0001".toByteArray(Charsets.ISO_8859_1)
    val truncatedHeaderMessages = runSession(protocol, truncatedHeader)
    assertThat(
        truncatedHeaderMessages.filterIsInstance<StreamOutboundMessage.Error>().map { it.code },
      )
      .containsExactly("invalid_binary_frame")

    val truncatedPayload =
      ByteArrayOutputStream()
        .apply {
          write("RCLI".toByteArray(Charsets.US_ASCII))
          write(byteArrayOf(0, 0, 0, 20))
          write(byteArrayOf(1, 2, 3))
        }
        .toByteArray()
    val truncatedPayloadMessages = runSession(protocol, truncatedPayload)
    assertThat(
        truncatedPayloadMessages.filterIsInstance<StreamOutboundMessage.Error>().map { it.code },
      )
      .containsExactly("invalid_binary_frame")

    val oversizedBinary =
      ByteArrayOutputStream()
        .apply {
          write("RCLI".toByteArray(Charsets.US_ASCII))
          write(byteArrayOf(0x7F, 0x00, 0x00, 0x00))
        }
        .toByteArray()
    val oversizedMessages = runSession(protocol, oversizedBinary)
    assertThat(oversizedMessages.filterIsInstance<StreamOutboundMessage.Error>().map { it.code })
      .containsExactly("frame_too_large")
  }

  @Test
  fun serve_malformedInputsAndOversizedLine_emitsErrorsAndRecoversCleanly() {
    val protocol =
      StreamProtocol(
        initialViewport = EmbeddedViewport.of(columns = 20, rows = 4),
        maxFrameBytes = 512,
      )
    val validDocBase64 = Base64.getEncoder().encodeToString(encodeGreetingDocument("Recovered"))
    val badRcBase64 = Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3, 4))
    val oversizedLine = "{\"type\":\"set_theme\",\"theme\":\"" + "x".repeat(600) + "\"}"

    val rawStream =
      ByteArrayOutputStream().apply {
        write("\r\n   \t  \r\n".toByteArray(Charsets.UTF_8))
        write("{not-valid-json\r\n".toByteArray(Charsets.UTF_8))
        write("""{"type":"unknown_command"}""".toByteArray(Charsets.UTF_8))
        write('\n'.code)
        write("""{"type":"load_document","dataBase64":"!!!bad-base64!!!"}""".toByteArray())
        write('\n'.code)
        write("""{"type":"load_document","dataBase64":"$badRcBase64"}""".toByteArray())
        write('\n'.code)
        write(oversizedLine.toByteArray(Charsets.UTF_8))
        write('\n'.code)
        write(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), '\n'.code.toByte()))
        write("""{"type":"key_event","key":"no_such_key"}""".toByteArray())
        write('\n'.code)
        write("""{"type":"key_event","key":"char","char":"ab"}""".toByteArray())
        write('\n'.code)
        write("""{"type":"key_event","key":"enter","char":"x"}""".toByteArray())
        write('\n'.code)
        write("""{"type":"key_event","key":"tab","modifiers":["hyper"]}""".toByteArray())
        write('\n'.code)
        write("""{"type":"mouse_event","kind":"hover","col":0,"row":0}""".toByteArray())
        write('\n'.code)
        write(
          """{"type":"mouse_event","kind":"down","col":0,"row":0,"button":"thumb"}""".toByteArray(),
        )
        write('\n'.code)
        write(
          """{"type":"mouse_event","kind":"down","col":0,"row":0,"pixelX":10.0}""".toByteArray(),
        )
        write('\n'.code)
        write("""{"type":"load_document","dataBase64":"$validDocBase64"}""".toByteArray())
        write('\n'.code)
        write("""{"type":"shutdown"}""".toByteArray())
        write('\n'.code)
      }

    val messages = runSession(protocol, rawStream.toByteArray())
    val errors = messages.filterIsInstance<StreamOutboundMessage.Error>()
    assertThat(errors.map { it.code })
      .containsExactly(
        "invalid_json",
        "invalid_json",
        "invalid_base64",
        "invalid_document",
        "frame_too_large",
        "invalid_json",
        "invalid_key_event",
        "invalid_key_event",
        "invalid_key_event",
        "invalid_key_event",
        "invalid_mouse_event",
        "invalid_mouse_event",
        "invalid_mouse_event",
      )
      .inOrder()

    // Session recovered after all 13 errors and rendered the trailing valid document.
    val frames = messages.filterIsInstance<StreamOutboundMessage.Frame>()
    assertThat(frames).hasSize(1)
    assertThat(frames.single().wire).contains("Recovered")
  }

  @Test
  fun serve_emitFramesFalse_suppressesFramesWhileEmittingControlAndFocusEvents() {
    val protocol =
      StreamProtocol(
        initialViewport = EmbeddedViewport.of(columns = 20, rows = 8),
        emitFrames = false,
      )
    val interactiveBase64 = Base64.getEncoder().encodeToString(encodeInteractiveActionsDocument())
    val greetingBase64 = Base64.getEncoder().encodeToString(encodeGreetingDocument("Plain"))

    val input =
      ndjsonLines(
        """{"type":"load_document","dataBase64":"$interactiveBase64"}""",
        """{"type":"key_event","key":"tab"}""",
        """{"type":"key_event","key":"enter"}""",
        """{"type":"key_event","key":"char","char":"😀","repeat":true}""",
        """{"type":"load_document","dataBase64":"$greetingBase64"}""",
        """{"type":"shutdown"}""",
      )

    val messages = runSession(protocol, input)
    assertThat(messages.filterIsInstance<StreamOutboundMessage.Frame>()).isEmpty()
    assertThat(messages.filterIsInstance<StreamOutboundMessage.Ready>()).hasSize(1)
    assertThat(messages.filterIsInstance<StreamOutboundMessage.CompatibilityReport>()).hasSize(2)
    assertThat(messages.filterIsInstance<StreamOutboundMessage.FocusChanged>())
      .containsExactly(
        StreamOutboundMessage.FocusChanged(10),
        StreamOutboundMessage.FocusChanged(null),
      )
      .inOrder()
    assertThat(messages.filterIsInstance<StreamOutboundMessage.HostAction>()).hasSize(3)
    assertThat(messages.filterIsInstance<StreamOutboundMessage.Error>()).isEmpty()
  }

  @Test
  fun constructorAndBinaryWriter_invalidArguments_throwIllegalArgument() {
    assertThrows<IllegalArgumentException> { StreamProtocol(maxFrameBytes = 0) }
    assertThrows<IllegalArgumentException> { StreamProtocol(maxFrameBytes = -10) }
    assertThrows<IllegalArgumentException> {
      StreamProtocol.writeBinaryDocumentFrame(ByteArrayOutputStream(), ByteArray(0))
    }
  }

  @Test
  fun serve_crlfExactMaxFrameBytesAndLoneSurrogate_enforcesExactBoundaries() {
    val exactLine = """{"type":"set_theme","theme":"dark"}"""
    val exactLen = exactLine.toByteArray(Charsets.UTF_8).size
    val protocol =
      StreamProtocol(
        initialViewport = EmbeddedViewport.of(columns = 16, rows = 4),
        maxFrameBytes = exactLen,
      )
    val overByOne = """{"type":"set_theme","theme":"light"}"""
    assertThat(overByOne.toByteArray(Charsets.UTF_8).size).isEqualTo(exactLen + 1)

    val input =
      (exactLine + "\r\n" + overByOne + "\r\n" + """{"type":"shutdown"}""" + "\r\n").toByteArray(
        Charsets.UTF_8,
      )
    val messages = runSession(protocol, input)
    assertThat(messages.filterIsInstance<StreamOutboundMessage.Error>().map { it.code })
      .containsExactly("frame_too_large")

    // Lone UTF-16 surrogate in key='char' must fail with invalid_key_event.
    val surrogateProtocol =
      StreamProtocol(initialViewport = EmbeddedViewport.of(columns = 16, rows = 4))
    val surrogateInput =
      ndjsonLines(
        """{"type":"key_event","key":"char","char":"\uD800"}""",
        """{"type":"shutdown"}""",
      )
    val surrogateMessages = runSession(surrogateProtocol, surrogateInput)
    assertThat(surrogateMessages.filterIsInstance<StreamOutboundMessage.Error>().map { it.code })
      .containsExactly("invalid_key_event")
  }

  private fun runSession(
    protocol: StreamProtocol,
    inputBytes: ByteArray,
  ): List<StreamOutboundMessage> {
    val output = ByteArrayOutputStream()
    protocol.serve(ByteArrayInputStream(inputBytes), output)
    return output
      .toString(Charsets.UTF_8.name())
      .lineSequence()
      .filter { it.isNotBlank() }
      .map { StreamProtocol.decodeOutbound(it) }
      .toList()
  }

  private fun ndjsonLines(vararg lines: String): ByteArray =
    (lines.joinToString("\n") + "\n").toByteArray(Charsets.UTF_8)

  private fun encodeFiveVariableDocument(): ByteArray = encodeDocument { wb ->
    writeV8Header(wb, width = 256, height = 128)
    NamedVariable.apply(wb, 42, NamedVariable.STRING_TYPE, "title")
    TextData.apply(wb, 42, "INIT")

    NamedVariable.apply(wb, 43, NamedVariable.FLOAT_TYPE, "ratio")
    FloatConstant.apply(wb, 43, 1.5f)
    TextFromFloat.apply(wb, 53, Utils.asNan(43), 2.toShort(), 1.toShort(), 0)

    NamedVariable.apply(wb, 44, NamedVariable.INT_TYPE, "count")
    IntegerConstant.apply(wb, 44, 0)
    TextData.apply(wb, 61, "ZERO")
    TextData.apply(wb, 62, "ONE")
    TextData.apply(wb, 63, "TWO")
    DataListIds.apply(wb, 60, intArrayOf(61, 62, 63))
    TextLookupInt.apply(wb, 54, 60, 44)

    NamedVariable.apply(wb, 45, NamedVariable.INT_TYPE, "flag")
    BooleanConstant.apply(wb, 45, false)
    TextData.apply(wb, 65, "FALSE")
    TextData.apply(wb, 66, "TRUE")
    DataListIds.apply(wb, 64, intArrayOf(65, 66))
    TextLookupInt.apply(wb, 55, 64, 45)

    NamedVariable.apply(wb, 46, NamedVariable.COLOR_TYPE, "accent")
    TextData.apply(wb, 57, "accent")
    ColorTheme.apply(wb, 46, 57, 0, 0, LIGHT_THEME_ARGB, DARK_THEME_ARGB)

    val paint =
      PaintBundle().apply {
        setColorId(46)
        setTextSize(16f)
      }
    PaintData.apply(wb, paint)
    DrawText.apply(wb, 42, 0, -1, 0, -1, 0f, 16f, false)
    DrawText.apply(wb, 53, 0, -1, 0, -1, 0f, 32f, false)
    DrawText.apply(wb, 54, 0, -1, 0, -1, 0f, 48f, false)
    DrawText.apply(wb, 55, 0, -1, 0, -1, 0f, 64f, false)
  }
}
