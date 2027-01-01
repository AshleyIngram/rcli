package codes.ingram.rcli.lib

import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.KeyEventType
import codes.ingram.rcli.core.events.KeyModifiers
import codes.ingram.rcli.core.events.MouseButton
import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.OpcodeDiagnostic
import codes.ingram.rcli.core.profile.ProfileCapabilities
import codes.ingram.rcli.core.profile.ProfileCompatibilityReport
import codes.ingram.rcli.core.profile.SupportLevel
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalColor
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.SerializationException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class StreamProtocolMessagesTest {
  @Test
  fun streamInboundMessage_allSevenVariants_roundTripPolymorphicJson() {
    val cases =
      listOf(
        "load_document" to StreamInboundMessage.LoadDocument(dataBase64 = "UkNMSQ=="),
        "set_variable" to
          StreamInboundMessage.SetVariable(
            name = "title",
            valueType = "string",
            stringValue = "hello",
          ),
        "set_theme" to StreamInboundMessage.SetTheme(theme = "dark"),
        "resize" to
          StreamInboundMessage.Resize(
            columns = 80,
            rows = 24,
            originCol = 4,
            originRow = 2,
            inlineMode = true,
            cellPixelWidth = 8.0f,
            cellPixelHeight = 16.0f,
            density = 1.0f,
          ),
        "key_event" to
          StreamInboundMessage.KeyEvent(
            key = "char",
            char = "x",
            modifiers = listOf("shift", "ctrl"),
            repeat = true,
          ),
        "mouse_event" to
          StreamInboundMessage.MouseEvent(
            kind = "scroll",
            col = 10,
            row = 5,
            button = "right",
            modifiers = listOf("alt"),
            pixelX = 84.5f,
            pixelY = 88.25f,
            scrollDeltaY = -3,
          ),
        "request_frame" to StreamInboundMessage.RequestFrame,
        "shutdown" to StreamInboundMessage.Shutdown,
      )

    for ((expectedType, message) in cases) {
      val json = STREAM_PROTOCOL_JSON.encodeToString(StreamInboundMessage.serializer(), message)
      assertThat(json).contains(""""type":"$expectedType"""")
      assertThat(json).doesNotContain("\n")
      val decoded = STREAM_PROTOCOL_JSON.decodeFromString(StreamInboundMessage.serializer(), json)
      assertThat(decoded).isEqualTo(message)
    }
  }

  @Test
  fun streamOutboundMessage_allSixVariants_roundTripPolymorphicJson() {
    val capabilities =
      StreamCapabilities(
        ansiLevel = "truecolor",
        synchronizedOutput = true,
        themeEvents = true,
        inlineGraphics = false,
        extendedKeyboard = true,
        variableTextSizing = false,
        extendedUnderlines = true,
      )
    val cases =
      listOf(
        "ready" to
          StreamOutboundMessage.Ready(
            profileId = "standard",
            columns = 80,
            rows = 24,
            capabilities = capabilities,
          ),
        "compatibility_report" to
          StreamOutboundMessage.CompatibilityReport(
            profileId = "standard",
            apiLevel = 8,
            isFullySupported = false,
            supportedCount = 10,
            approximatedCount = 2,
            unsupportedCount = 1,
            unsupportedOpcodes = listOf(99),
            approximatedOpcodes = listOf(42, 43),
          ),
        "host_action" to
          StreamOutboundMessage.HostAction(
            name = "submit",
            value = "42",
            valueType = "int",
          ),
        "focus_changed" to StreamOutboundMessage.FocusChanged(focusedComponentId = 12),
        "focus_changed" to StreamOutboundMessage.FocusChanged(focusedComponentId = null),
        "frame" to
          StreamOutboundMessage.Frame(
            wire = "\u001b[1;1Hhi",
            columns = 80,
            rows = 24,
            needsRepaint = true,
            nextWakeDelayMs = 16L,
          ),
        "frame" to
          StreamOutboundMessage.Frame(
            wire = "",
            columns = 80,
            rows = 24,
            needsRepaint = false,
            nextWakeDelayMs = null,
          ),
        "error" to StreamOutboundMessage.Error(code = "invalid_json", message = "bad payload"),
      )

    for ((expectedType, message) in cases) {
      val json = STREAM_PROTOCOL_JSON.encodeToString(StreamOutboundMessage.serializer(), message)
      assertThat(json).contains(""""type":"$expectedType"""")
      assertThat(json).doesNotContain("\n")
      assertThat(json).doesNotContain(":null")
      val decoded = STREAM_PROTOCOL_JSON.decodeFromString(StreamOutboundMessage.serializer(), json)
      assertThat(decoded).isEqualTo(message)
    }
  }

  @Test
  fun streamInboundMessage_unknownExtraFields_ignoredCleanly() {
    val json =
      """{"type":"set_theme","theme":"dark","protocolVersion":2,"extra":{"nested":[1,2,3]}}"""

    val decoded = STREAM_PROTOCOL_JSON.decodeFromString(StreamInboundMessage.serializer(), json)

    assertThat(decoded).isEqualTo(StreamInboundMessage.SetTheme(theme = "dark"))
  }

  @Test
  fun streamInboundMessage_missingOrUnknownTypeDiscriminator_throwsSerializationException() {
    assertThrows<SerializationException> {
      STREAM_PROTOCOL_JSON.decodeFromString(
        StreamInboundMessage.serializer(),
        """{"theme":"dark"}""",
      )
    }
    assertThrows<SerializationException> {
      STREAM_PROTOCOL_JSON.decodeFromString(
        StreamInboundMessage.serializer(),
        """{"type":"unknown_command"}""",
      )
    }
    assertThrows<SerializationException> {
      STREAM_PROTOCOL_JSON.decodeFromString(StreamInboundMessage.serializer(), """{"type":""")
    }
  }

  @Test
  fun streamInboundMessage_missingOrMistypedRequiredField_throwsSerializationException() {
    val invalidPayloads =
      listOf(
        """{"type":"resize","columns":60}""",
        """{"type":"resize","columns":"wide","rows":20}""",
        """{"type":"mouse_event","kind":"down","col":1}""",
        """{"type":"load_document"}""",
        """{"type":"set_variable","stringValue":"x"}""",
        """{"type":"set_variable","name":"accent","colorValue":"#FF0000"}""",
      )

    for (payload in invalidPayloads) {
      assertThrows<SerializationException> {
        STREAM_PROTOCOL_JSON.decodeFromString(StreamInboundMessage.serializer(), payload)
      }
    }
  }

  @Test
  fun resize_partialJson_leavesPlacementInlineAndMetricsNull() {
    val decoded =
      STREAM_PROTOCOL_JSON.decodeFromString(
        StreamInboundMessage.serializer(),
        """{"type":"resize","columns":60,"rows":20}""",
      ) as StreamInboundMessage.Resize

    assertThat(decoded.columns).isEqualTo(60)
    assertThat(decoded.rows).isEqualTo(20)
    assertThat(decoded.originCol).isNull()
    assertThat(decoded.originRow).isNull()
    assertThat(decoded.inlineMode).isNull()
    assertThat(decoded.cellPixelWidth).isNull()
    assertThat(decoded.cellPixelHeight).isNull()
    assertThat(decoded.density).isNull()

    val encoded = STREAM_PROTOCOL_JSON.encodeToString(StreamInboundMessage.serializer(), decoded)
    assertThat(encoded).isEqualTo("""{"type":"resize","columns":60,"rows":20}""")
  }

  @Test
  fun resize_explicitPlacementAndMetrics_decodesAllFieldsAccurately() {
    val full =
      STREAM_PROTOCOL_JSON.decodeFromString(
        StreamInboundMessage.serializer(),
        """{"type":"resize","columns":100,"rows":30,"originCol":4,"originRow":2,""" +
          """"inlineMode":true,"cellPixelWidth":9.0,"cellPixelHeight":18.0,"density":1.125}""",
      ) as StreamInboundMessage.Resize

    assertThat(full)
      .isEqualTo(
        StreamInboundMessage.Resize(
          columns = 100,
          rows = 30,
          originCol = 4,
          originRow = 2,
          inlineMode = true,
          cellPixelWidth = 9.0f,
          cellPixelHeight = 18.0f,
          density = 1.125f,
        ),
      )

    val explicitZeroAndFalse =
      STREAM_PROTOCOL_JSON.decodeFromString(
        StreamInboundMessage.serializer(),
        """{"type":"resize","columns":80,"rows":24,"originCol":0,"originRow":0,""" +
          """"inlineMode":false}""",
      ) as StreamInboundMessage.Resize

    assertThat(explicitZeroAndFalse.originCol).isEqualTo(0)
    assertThat(explicitZeroAndFalse.originRow).isEqualTo(0)
    assertThat(explicitZeroAndFalse.inlineMode).isFalse()
  }

  @Test
  fun toStreamCapabilities_profileCapabilities_mapsAnsiLevelLowercaseAndFlags() {
    val allEnabled =
      ProfileCapabilities(
          ansiLevel = AnsiLevel.TRUECOLOR,
          synchronizedOutput = true,
          themeEvents = true,
          inlineGraphics = true,
          extendedKeyboard = true,
          variableTextSizing = true,
          extendedUnderlines = true,
        )
        .toStreamCapabilities()
    assertThat(allEnabled)
      .isEqualTo(
        StreamCapabilities(
          ansiLevel = "truecolor",
          synchronizedOutput = true,
          themeEvents = true,
          inlineGraphics = true,
          extendedKeyboard = true,
          variableTextSizing = true,
          extendedUnderlines = true,
        ),
      )

    val encoded = STREAM_PROTOCOL_JSON.encodeToString(StreamCapabilities.serializer(), allEnabled)
    assertThat(STREAM_PROTOCOL_JSON.decodeFromString(StreamCapabilities.serializer(), encoded))
      .isEqualTo(allEnabled)

    val levelNames =
      AnsiLevel.entries.map { level ->
        ProfileCapabilities(ansiLevel = level).toStreamCapabilities().ansiLevel
      }
    assertThat(levelNames).containsExactly("none", "ansi16", "ansi256", "truecolor").inOrder()
  }

  @Test
  fun toOutboundMessage_profileCompatibilityReport_mapsCountsAndFilteredOpcodes() {
    val mixedReport =
      ProfileCompatibilityReport(
        profileId = "standard",
        apiLevel = 8,
        declaredProfiles = 1,
        totalOperations = 12,
        diagnostics =
          listOf(
            OpcodeDiagnostic(opcode = 1, name = "HEADER", supportLevel = SupportLevel.SUPPORTED, 1),
            OpcodeDiagnostic(opcode = 2, name = "TEXT", supportLevel = SupportLevel.SUPPORTED, 5),
            OpcodeDiagnostic(
              opcode = 10,
              name = "DRAW_PATH",
              supportLevel = SupportLevel.APPROXIMATED,
              count = 3,
            ),
            OpcodeDiagnostic(
              opcode = 11,
              name = "CLIP_RECT",
              supportLevel = SupportLevel.APPROXIMATED,
              count = 1,
            ),
            OpcodeDiagnostic(
              opcode = 99,
              name = "SHADER",
              supportLevel = SupportLevel.UNSUPPORTED,
              count = 2,
            ),
          ),
      )

    assertThat(mixedReport.toOutboundMessage())
      .isEqualTo(
        StreamOutboundMessage.CompatibilityReport(
          profileId = "standard",
          apiLevel = 8,
          isFullySupported = false,
          supportedCount = 2,
          approximatedCount = 2,
          unsupportedCount = 1,
          unsupportedOpcodes = listOf(99),
          approximatedOpcodes = listOf(10, 11),
        ),
      )

    val fullReport =
      ProfileCompatibilityReport(
        profileId = "kitty",
        apiLevel = 8,
        declaredProfiles = 1,
        totalOperations = 2,
        diagnostics =
          listOf(
            OpcodeDiagnostic(opcode = 1, name = "HEADER", supportLevel = SupportLevel.SUPPORTED, 1),
          ),
      )
    val fullOutbound = fullReport.toOutboundMessage()
    assertThat(fullOutbound.isFullySupported).isTrue()
    assertThat(fullOutbound.unsupportedOpcodes).isEmpty()
    assertThat(fullOutbound.approximatedOpcodes).isEmpty()
  }

  @Test
  fun toOutboundMessage_hostActionEvent_encodesIdAndNamedValueTypes() {
    val idAction =
      HostActionEvent.IdAction(id = 42, metadata = "line1\n\"quoted\"").toOutboundMessage()
    assertThat(idAction)
      .isEqualTo(
        StreamOutboundMessage.HostAction(actionId = 42, metadata = "line1\n\"quoted\""),
      )
    val encodedId =
      STREAM_PROTOCOL_JSON.encodeToString(StreamOutboundMessage.serializer(), idAction)
    assertThat(encodedId).doesNotContain("\n")
    assertThat(STREAM_PROTOCOL_JSON.decodeFromString(StreamOutboundMessage.serializer(), encodedId))
      .isEqualTo(idAction)

    assertThat(HostActionEvent.NamedAction("empty", null).toOutboundMessage())
      .isEqualTo(StreamOutboundMessage.HostAction(name = "empty", value = null, valueType = null))
    assertThat(HostActionEvent.NamedAction("greet", "hello").toOutboundMessage())
      .isEqualTo(
        StreamOutboundMessage.HostAction(name = "greet", value = "hello", valueType = "string"),
      )
    assertThat(HostActionEvent.NamedAction("count", 7).toOutboundMessage())
      .isEqualTo(StreamOutboundMessage.HostAction(name = "count", value = "7", valueType = "int"))
    assertThat(HostActionEvent.NamedAction("ratio", 1.5f).toOutboundMessage())
      .isEqualTo(
        StreamOutboundMessage.HostAction(name = "ratio", value = "1.5", valueType = "float"),
      )
    assertThat(HostActionEvent.NamedAction("flag", true).toOutboundMessage())
      .isEqualTo(
        StreamOutboundMessage.HostAction(name = "flag", value = "true", valueType = "boolean"),
      )
    assertThat(HostActionEvent.NamedAction("ts", 9_000_000_000L).toOutboundMessage())
      .isEqualTo(
        StreamOutboundMessage.HostAction(name = "ts", value = "9000000000", valueType = "long"),
      )
    assertThat(HostActionEvent.NamedAction("precise", 2.25).toOutboundMessage())
      .isEqualTo(
        StreamOutboundMessage.HostAction(name = "precise", value = "2.25", valueType = "double"),
      )
    val anonymous =
      object : Any() {
        override fun toString(): String = "anonValue"
      }
    assertThat(HostActionEvent.NamedAction("custom", anonymous).toOutboundMessage())
      .isEqualTo(
        StreamOutboundMessage.HostAction(
          name = "custom",
          value = "anonValue",
          valueType = "object",
        ),
      )
  }
}

class StreamProtocolMessageParsingTest {
  @Test
  fun parseStreamTheme_validCaseInsensitiveAndTrimmed_returnsExpectedTheme() {
    assertThat(parseStreamTheme("light")).isEqualTo(TerminalTheme.LIGHT)
    assertThat(parseStreamTheme("DARK")).isEqualTo(TerminalTheme.DARK)
    assertThat(parseStreamTheme("  unspecified  ")).isEqualTo(TerminalTheme.UNKNOWN)
    assertThat(parseStreamTheme("Unknown")).isEqualTo(TerminalTheme.UNKNOWN)
  }

  @Test
  fun parseStreamTheme_invalidOrBlankTheme_throwsIllegalArgument() {
    for (invalid in listOf("", "   ", "sepia", "system")) {
      assertThrows<IllegalArgumentException> { parseStreamTheme(invalid) }
    }
  }

  @Test
  fun resolveVariableValue_allFiveValidTypesWithOptionalType_returnsTypedValues() {
    assertThat(
        resolveVariableValue(
          StreamInboundMessage.SetVariable(name = "title", stringValue = "hello"),
        ),
      )
      .isEqualTo("hello")
    assertThat(
        resolveVariableValue(
          StreamInboundMessage.SetVariable(
            name = "ratio",
            valueType = "  FLOAT  ",
            floatValue = -3.25f,
          ),
        ),
      )
      .isEqualTo(-3.25f)
    assertThat(
        resolveVariableValue(
          StreamInboundMessage.SetVariable(name = "count", valueType = "int", intValue = 42),
        ),
      )
      .isEqualTo(42)
    assertThat(
        resolveVariableValue(
          StreamInboundMessage.SetVariable(
            name = "enabled",
            valueType = "boolean",
            booleanValue = false,
          ),
        ),
      )
      .isEqualTo(false)
    assertThat(
        resolveVariableValue(
          StreamInboundMessage.SetVariable(
            name = "accent",
            valueType = "color",
            colorValue = 0x80112233L,
          ),
        ),
      )
      .isEqualTo(TerminalColor.Rgb(0x80112233.toInt()))
  }

  @Test
  fun resolveVariableValue_unsignedArgbBoundsFromJson_returnsMatchingRgb() {
    val cases =
      listOf(
        "0" to TerminalColor.Rgb(0),
        "4294901760" to TerminalColor.Rgb(0xFFFF0000.toInt()),
        "4294967295" to TerminalColor.Rgb(-1),
      )

    for ((rawNumber, expectedColor) in cases) {
      val message =
        STREAM_PROTOCOL_JSON.decodeFromString(
          StreamInboundMessage.serializer(),
          """{"type":"set_variable","name":"accent","colorValue":$rawNumber}""",
        ) as StreamInboundMessage.SetVariable

      val resolved = resolveVariableValue(message) as TerminalColor.Rgb

      assertThat(resolved).isEqualTo(expectedColor)
    }
    val opaqueRed =
      resolveVariableValue(
        StreamInboundMessage.SetVariable(name = "accent", colorValue = 0xFFFF0000L),
      )
        as TerminalColor.Rgb
    assertThat(listOf(opaqueRed.alpha, opaqueRed.red, opaqueRed.green, opaqueRed.blue))
      .containsExactly(0xFF, 0xFF, 0, 0)
      .inOrder()
  }

  @Test
  fun resolveVariableValue_colorOutsideUnsignedArgbRange_throwsIllegalArgument() {
    for (outOfRange in listOf(-1L, Int.MIN_VALUE.toLong(), 0x1_0000_0000L, Long.MAX_VALUE)) {
      assertThrows<IllegalArgumentException> {
        resolveVariableValue(
          StreamInboundMessage.SetVariable(name = "accent", colorValue = outOfRange),
        )
      }
    }
    assertThrows<IllegalArgumentException> {
      resolveVariableValue(
        StreamInboundMessage.SetVariable(name = "accent", valueType = "int", colorValue = 1L),
      )
    }
  }

  @Test
  fun resolveVariableValue_clearTrueWithoutValues_returnsNull() {
    val result =
      resolveVariableValue(StreamInboundMessage.SetVariable(name = "title", clear = true))
    assertThat(result).isNull()
  }

  @Test
  fun resolveVariableValue_invalidNameOrConflictsOrNonFiniteFloat_throwsIllegalArgument() {
    val invalidCases =
      listOf(
        StreamInboundMessage.SetVariable(name = "", stringValue = "x"),
        StreamInboundMessage.SetVariable(name = "   ", stringValue = "x"),
        StreamInboundMessage.SetVariable(name = "title"),
        StreamInboundMessage.SetVariable(name = "title", stringValue = "a", intValue = 1),
        StreamInboundMessage.SetVariable(name = "title", clear = true, stringValue = "x"),
        StreamInboundMessage.SetVariable(name = "title", clear = true, valueType = "string"),
        StreamInboundMessage.SetVariable(name = "title", valueType = "int", stringValue = "1"),
        StreamInboundMessage.SetVariable(name = "title", valueType = "bytes", stringValue = "1"),
        StreamInboundMessage.SetVariable(name = "ratio", floatValue = Float.NaN),
        StreamInboundMessage.SetVariable(name = "ratio", floatValue = Float.POSITIVE_INFINITY),
        StreamInboundMessage.SetVariable(name = "ratio", floatValue = Float.NEGATIVE_INFINITY),
      )

    for (invalid in invalidCases) {
      assertThrows<IllegalArgumentException> { resolveVariableValue(invalid) }
    }
  }

  @Test
  fun parseStreamKeyEvent_allNamedKeysCaseInsensitiveAndModifiers_returnsExpectedKey() {
    val expectedNamed =
      listOf(
        "enter" to KeyCode.Enter,
        "RETURN" to KeyCode.Enter,
        " tab " to KeyCode.Tab,
        "escape" to KeyCode.Escape,
        "ESC" to KeyCode.Escape,
        "backspace" to KeyCode.Backspace,
        "delete" to KeyCode.Delete,
        "del" to KeyCode.Delete,
        "up" to KeyCode.Up,
        "down" to KeyCode.Down,
        "left" to KeyCode.Left,
        "right" to KeyCode.Right,
        "home" to KeyCode.Home,
        "end" to KeyCode.End,
        "page_up" to KeyCode.PageUp,
        "pageup" to KeyCode.PageUp,
        "page_down" to KeyCode.PageDown,
        "pagedown" to KeyCode.PageDown,
        "space" to KeyCode.Char(' '.code),
      )

    for ((rawKey, expectedCode) in expectedNamed) {
      val event = parseStreamKeyEvent(StreamInboundMessage.KeyEvent(key = rawKey))
      assertThat(event)
        .isEqualTo(
          TerminalInputEvent.Key(
            code = expectedCode,
            modifiers = KeyModifiers.NONE,
            type = KeyEventType.PRESS,
          ),
        )
    }

    val modifiedRepeat =
      parseStreamKeyEvent(
        StreamInboundMessage.KeyEvent(
          key = "tab",
          modifiers = listOf("SHIFT", " alt ", "control", "cmd"),
          repeat = true,
        ),
      )
    assertThat(modifiedRepeat)
      .isEqualTo(
        TerminalInputEvent.Key(
          code = KeyCode.Tab,
          modifiers = KeyModifiers(shift = true, alt = true, ctrl = true, meta = true),
          type = KeyEventType.REPEAT,
        ),
      )

    val aliasModifiers =
      parseStreamKeyEvent(
        StreamInboundMessage.KeyEvent(key = "up", modifiers = listOf("ctrl", "super", "meta")),
      )
    assertThat(aliasModifiers.modifiers).isEqualTo(KeyModifiers(ctrl = true, meta = true))
  }

  @Test
  fun parseStreamKeyEvent_charSingleCodePointAndSupplementaryEmoji_returnsCharKeyCode() {
    val ascii = parseStreamKeyEvent(StreamInboundMessage.KeyEvent(key = "char", char = "A"))
    assertThat(ascii.code).isEqualTo(KeyCode.Char('A'.code))

    val cjk = parseStreamKeyEvent(StreamInboundMessage.KeyEvent(key = " CHAR ", char = "漢"))
    assertThat(cjk.code).isEqualTo(KeyCode.Char("漢".codePointAt(0)))

    val emoji =
      parseStreamKeyEvent(StreamInboundMessage.KeyEvent(key = "char", char = "\uD83D\uDE00"))
    assertThat(emoji.code).isEqualTo(KeyCode.Char(0x1F600))
  }

  @Test
  fun parseStreamKeyEvent_invalidKeyCharOrModifier_throwsIllegalArgument() {
    val invalidCases =
      listOf(
        StreamInboundMessage.KeyEvent(key = "char", char = null),
        StreamInboundMessage.KeyEvent(key = "char", char = ""),
        StreamInboundMessage.KeyEvent(key = "char", char = "ab"),
        StreamInboundMessage.KeyEvent(key = "char", char = "\uD800"),
        StreamInboundMessage.KeyEvent(key = "char", char = "\uDC00"),
        StreamInboundMessage.KeyEvent(key = "enter", char = "a"),
        StreamInboundMessage.KeyEvent(key = "f99"),
        StreamInboundMessage.KeyEvent(key = "   "),
        StreamInboundMessage.KeyEvent(key = "enter", modifiers = listOf("hyper")),
      )

    for (invalid in invalidCases) {
      assertThrows<IllegalArgumentException> { parseStreamKeyEvent(invalid) }
    }
  }

  @Test
  fun parseStreamMouseEvent_allKindsButtonsCoordinatesAndModifiers_returnsExpectedPointer() {
    val kinds =
      listOf(
        "down" to PointerKind.DOWN,
        "PRESS" to PointerKind.DOWN,
        "move" to PointerKind.MOVE,
        "drag" to PointerKind.MOVE,
        "up" to PointerKind.UP,
        "release" to PointerKind.UP,
        "scroll" to PointerKind.SCROLL,
        "wheel" to PointerKind.SCROLL,
        " cancel " to PointerKind.CANCEL,
      )
    for ((rawKind, expectedKind) in kinds) {
      val pointer =
        parseStreamMouseEvent(StreamInboundMessage.MouseEvent(kind = rawKind, col = 3, row = 4))
      assertThat(pointer.kind).isEqualTo(expectedKind)
      assertThat(pointer.col).isEqualTo(3)
      assertThat(pointer.row).isEqualTo(4)
      assertThat(pointer.button).isEqualTo(MouseButton.LEFT)
    }

    val buttons =
      listOf(
        "LEFT" to MouseButton.LEFT,
        " middle " to MouseButton.MIDDLE,
        "right" to MouseButton.RIGHT,
        "none" to MouseButton.NONE,
      )
    for ((rawButton, expectedButton) in buttons) {
      val pointer =
        parseStreamMouseEvent(
          StreamInboundMessage.MouseEvent(kind = "down", col = 0, row = 0, button = rawButton),
        )
      assertThat(pointer.button).isEqualTo(expectedButton)
    }

    val full =
      parseStreamMouseEvent(
        StreamInboundMessage.MouseEvent(
          kind = "scroll",
          col = 12,
          row = 7,
          button = "none",
          modifiers = listOf("shift", "ctrl"),
          pixelX = 96.5f,
          pixelY = 112.25f,
          scrollDeltaY = -2,
        ),
      )
    assertThat(full)
      .isEqualTo(
        TerminalInputEvent.Pointer(
          kind = PointerKind.SCROLL,
          col = 12,
          row = 7,
          button = MouseButton.NONE,
          modifiers = KeyModifiers(shift = true, ctrl = true),
          scrollDeltaY = -2,
          pixelX = 96.5f,
          pixelY = 112.25f,
        ),
      )
  }

  @Test
  fun parseStreamMouseEvent_invalidKindButtonPixelsOrModifier_throwsIllegalArgument() {
    val invalidCases =
      listOf(
        StreamInboundMessage.MouseEvent(kind = "hover", col = 0, row = 0),
        StreamInboundMessage.MouseEvent(kind = "", col = 0, row = 0),
        StreamInboundMessage.MouseEvent(kind = "down", col = 0, row = 0, button = "primary"),
        StreamInboundMessage.MouseEvent(kind = "down", col = 0, row = 0, pixelX = 10f),
        StreamInboundMessage.MouseEvent(kind = "down", col = 0, row = 0, pixelY = 20f),
        StreamInboundMessage.MouseEvent(
          kind = "down",
          col = 0,
          row = 0,
          pixelX = Float.NaN,
          pixelY = 20f,
        ),
        StreamInboundMessage.MouseEvent(
          kind = "down",
          col = 0,
          row = 0,
          pixelX = 10f,
          pixelY = Float.POSITIVE_INFINITY,
        ),
        StreamInboundMessage.MouseEvent(
          kind = "down",
          col = 0,
          row = 0,
          modifiers = listOf("fn"),
        ),
      )

    for (invalid in invalidCases) {
      assertThrows<IllegalArgumentException> { parseStreamMouseEvent(invalid) }
    }
  }
}
