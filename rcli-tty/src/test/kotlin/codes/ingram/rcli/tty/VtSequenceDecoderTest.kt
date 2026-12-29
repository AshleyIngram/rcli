package codes.ingram.rcli.tty

import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.KeyEventType
import codes.ingram.rcli.core.events.KeyModifiers
import codes.ingram.rcli.core.events.MouseButton
import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.profile.TerminalTheme
import com.google.common.truth.Truth.assertThat
import java.nio.charset.StandardCharsets
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class VtSequenceDecoderTest {
  @Test
  fun resize_pixelDimensionInvariants_enforcesPairedPositive() {
    val size = TerminalSize(80, 24)
    val withoutPixels = TerminalEvent.Resize(size)
    assertThat(withoutPixels.pixelWidth).isNull()
    assertThat(withoutPixels.pixelHeight).isNull()

    val withPixels = TerminalEvent.Resize(size, pixelWidth = 1280, pixelHeight = 768)
    assertThat(withPixels.pixelWidth).isEqualTo(1280)
    assertThat(withPixels.pixelHeight).isEqualTo(768)

    assertFailsWith<IllegalArgumentException> {
      TerminalEvent.Resize(size, pixelWidth = 1280, pixelHeight = null)
    }
    assertFailsWith<IllegalArgumentException> {
      TerminalEvent.Resize(size, pixelWidth = null, pixelHeight = 768)
    }
    assertFailsWith<IllegalArgumentException> {
      TerminalEvent.Resize(size, pixelWidth = 0, pixelHeight = 768)
    }
    assertFailsWith<IllegalArgumentException> {
      TerminalEvent.Resize(size, pixelWidth = 1280, pixelHeight = 0)
    }
    assertFailsWith<IllegalArgumentException> {
      TerminalEvent.Resize(size, pixelWidth = -1, pixelHeight = 768)
    }
  }

  @Test
  fun feed_ss3UnmodifiedKeysAndKeypad_decodesArrowsFunctionKeysAndKeypadChars() {
    val stream =
      "\u001BOA\u001BOB\u001BOC\u001BOD\u001BOH\u001BOF" +
        "\u001BOP\u001BOQ\u001BOR\u001BOS\u001BOM\u001BOX" +
        "\u001BOj\u001BOk\u001BOl\u001BOm\u001BOn\u001BOo" +
        "\u001BOp\u001BOq\u001BOr\u001BOs\u001BOt\u001BOu\u001BOv\u001BOw\u001BOx\u001BOy"
    val keypadChars =
      listOf('*', '+', ',', '-', '.', '/', '0', '1', '2', '3', '4', '5', '6', '7', '8', '9')
    val expected =
      listOf(
        keyOf(KeyCode.Up),
        keyOf(KeyCode.Down),
        keyOf(KeyCode.Right),
        keyOf(KeyCode.Left),
        keyOf(KeyCode.Home),
        keyOf(KeyCode.End),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F1),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F2),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F3),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F4),
        keyOf(KeyCode.Enter),
        keyOf(KeyCode.Char('='.code)),
      ) + keypadChars.map { keyOf(KeyCode.Char(it.code)) }

    assertThat(feedUtf8(stream)).containsExactlyElementsIn(expected).inOrder()
  }

  @Test
  fun feed_ss3ModifiedAndInvalidSequences_decodesModifiersAndIgnoresUnknown() {
    val stream = "\u001BO2P\u001BO3Q\u001BO5A\u001BO9S\u001BOZ\u001BO2Z"
    assertThat(feedUtf8(stream))
      .containsExactly(
        TerminalEvent.SpecialKeyEvent(SpecialKey.F1, KeyModifiers(shift = true)),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F2, KeyModifiers(alt = true)),
        keyOf(KeyCode.Up, KeyModifiers(ctrl = true)),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F4, KeyModifiers(meta = true)),
      )
      .inOrder()

    // Negative control: invalid modDigit values passed directly to decodeSs3 emit nothing.
    val out = mutableListOf<TerminalEvent>()
    VtSequenceDecoder.decodeSs3('A', modDigit = 1, out = out)
    VtSequenceDecoder.decodeSs3('A', modDigit = 10, out = out)
    VtSequenceDecoder.decodeSs3('A', modDigit = -1, out = out)
    assertThat(out).isEmpty()
  }

  @Test
  fun feed_csiCursorHomeEndAndBackTab_decodesModifiersAndEventTypes() {
    val stream =
      "\u001B[A\u001B[1B\u001B[1;2C\u001B[1;5D\u001B[H\u001B[1;3F" +
        "\u001B[Z\u001B[1;5Z\u001B[1;:3A\u001B[1;1:2B\u001B[1;9H"
    assertThat(feedUtf8(stream))
      .containsExactly(
        keyOf(KeyCode.Up),
        keyOf(KeyCode.Down),
        keyOf(KeyCode.Right, KeyModifiers(shift = true)),
        keyOf(KeyCode.Left, KeyModifiers(ctrl = true)),
        keyOf(KeyCode.Home),
        keyOf(KeyCode.End, KeyModifiers(alt = true)),
        keyOf(KeyCode.Tab, KeyModifiers(shift = true)),
        keyOf(KeyCode.Tab, KeyModifiers(shift = true, ctrl = true)),
        keyOf(KeyCode.Up, KeyModifiers.NONE, KeyEventType.RELEASE),
        keyOf(KeyCode.Down, KeyModifiers.NONE, KeyEventType.REPEAT),
        keyOf(KeyCode.Home, KeyModifiers(meta = true)),
      )
      .inOrder()
  }

  @Test
  fun feed_csiF1ToF4AndCprDisambiguation_acceptsValidF3AndRejectsCpr() {
    val validStream =
      "\u001B[P\u001B[1Q\u001B[R\u001B[1;2R\u001B[1;1:1R\u001B[1;1:2R\u001B[1;:3R\u001B[1;5S"
    assertThat(feedUtf8(validStream))
      .containsExactly(
        TerminalEvent.SpecialKeyEvent(SpecialKey.F1),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F2),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F3),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F3, KeyModifiers(shift = true)),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F3, KeyModifiers.NONE, KeyEventType.PRESS),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F3, KeyModifiers.NONE, KeyEventType.REPEAT),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F3, KeyModifiers.NONE, KeyEventType.RELEASE),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F4, KeyModifiers(ctrl = true)),
      )
      .inOrder()

    // Negative controls: CPR responses and ambiguous bare 1;1R / 1R / 1;65R must be ignored.
    val ignoredCprs = "\u001B[1R\u001B[1;1R\u001B[12;40R\u001B[1;65R\u001B[1;R"
    assertThat(feedUtf8(ignoredCprs)).isEmpty()
  }

  @Test
  fun feed_csiInvalidLeadingParamOrIntermediates_ignoresMalformedSequences() {
    val malformed =
      "\u001B[2A\u001B[0A\u001B[1;2;3A\u001B[1;0A\u001B[1;1:4A\u001B[1;1:2:3A" +
        "\u001B[1\$A\u001B[?1A\u001B[>0c\u001B[E\u001B[<0;1;1A\u001B[?997;1m"
    assertThat(feedUtf8(malformed)).isEmpty()
  }

  @Test
  fun feed_csiTildeKeysAndGaps_decodesNavigationFunctionKeysAndIgnoresUnknown() {
    val valid =
      "\u001B[1~\u001B[2~\u001B[3~\u001B[4~\u001B[5~\u001B[6~\u001B[7~\u001B[8~" +
        "\u001B[11~\u001B[12~\u001B[13~\u001B[14~\u001B[15~" +
        "\u001B[17~\u001B[18~\u001B[19~\u001B[20~\u001B[21~" +
        "\u001B[23~\u001B[24~\u001B[3;9:3~"
    assertThat(feedUtf8(valid))
      .containsExactly(
        keyOf(KeyCode.Home),
        TerminalEvent.SpecialKeyEvent(SpecialKey.INSERT),
        keyOf(KeyCode.Delete),
        keyOf(KeyCode.End),
        keyOf(KeyCode.PageUp),
        keyOf(KeyCode.PageDown),
        keyOf(KeyCode.Home),
        keyOf(KeyCode.End),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F1),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F2),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F3),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F4),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F5),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F6),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F7),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F8),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F9),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F10),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F11),
        TerminalEvent.SpecialKeyEvent(SpecialKey.F12),
        keyOf(KeyCode.Delete, KeyModifiers(meta = true), KeyEventType.RELEASE),
      )
      .inOrder()

    // Negative controls: VT220 gaps (16, 22), stray paste end (201), invalid mod, unknown codes.
    val ignored = "\u001B[16~\u001B[22~\u001B[201~\u001B[99~\u001B[3;0~\u001B[~\u001B[3;1;2~"
    assertThat(feedUtf8(ignored)).isEmpty()
  }

  @Test
  fun feed_csiModifyOtherKeys_decodesValidAndRejectsInvalidModifiersOrCodepoints() {
    val stream =
      "\u001B[27;5;13~\u001B[27;2;65~\u001B[27;5;9~\u001B[27;3;127~" +
        "\u001B[27;0;13~\u001B[27;5;55296~\u001B[27;5;9999999999~\u001B[28;5;13~"
    assertThat(feedUtf8(stream))
      .containsExactly(
        keyOf(KeyCode.Enter, KeyModifiers(ctrl = true)),
        keyOf(KeyCode.Char('A'.code), KeyModifiers(shift = true)),
        keyOf(KeyCode.Tab, KeyModifiers(ctrl = true)),
        keyOf(KeyCode.Backspace, KeyModifiers(alt = true)),
      )
      .inOrder()
  }

  @Test
  fun feed_kittyCsiUCharactersAndChords_resolvesShiftedAndAssociatedText() {
    val stream =
      "\u001B[97u" + // 'a'
        "\u001B[99;5u" + // Ctrl+c
        "\u001B[97:65;2u" + // Shift+a with shifted 'A' -> 'A'
        "\u001B[97:65;1u" + // unshifted 'a' with alternate 'A' -> 'a'
        "\u001B[99:67;6u" + // Ctrl+Shift+c -> keeps lowercase 'c' because ctrl is set
        "\u001B[49:33;2;33u" + // Shift+1 with text '!' -> '!'
        "\u001B[0;1;97:98u" + // multi-codepoint associated text -> 'a', 'b'
        "\u001B[128640u" + // emoji U+1F680
        "\u001B[97::97;1u" // base layout key validated and ignored
    assertThat(feedUtf8(stream))
      .containsExactly(
        keyOf(KeyCode.Char('a'.code)),
        keyOf(KeyCode.Char('c'.code), KeyModifiers(ctrl = true)),
        keyOf(KeyCode.Char('A'.code), KeyModifiers(shift = true)),
        keyOf(KeyCode.Char('a'.code)),
        keyOf(KeyCode.Char('c'.code), KeyModifiers(shift = true, ctrl = true)),
        keyOf(KeyCode.Char('!'.code), KeyModifiers(shift = true)),
        keyOf(KeyCode.Char('a'.code)),
        keyOf(KeyCode.Char('b'.code)),
        keyOf(KeyCode.Char(0x1F680)),
        keyOf(KeyCode.Char('a'.code)),
      )
      .inOrder()
  }

  @Test
  fun feed_kittyCsiUEventTypesAndLockBits_decodesOmittedModAndIgnoresLockBits() {
    val stream =
      "\u001B[97;:3u" + // omitted modifier + RELEASE
        "\u001B[97;1:2u" + // explicit 1 + REPEAT
        "\u001B[97;1:1u" + // explicit 1 + PRESS
        "\u001B[97;65u" + // CapsLock (64) ignored -> NONE
        "\u001B[97;129u" + // NumLock (128) ignored -> NONE
        "\u001B[97;194u" + // Shift (1) + CapsLock (64) + NumLock (128) -> Shift only
        "\u001B[97;17u" + // Hyper (16) -> meta
        "\u001B[97;33u" // Meta (32) -> meta
    assertThat(feedUtf8(stream))
      .containsExactly(
        keyOf(KeyCode.Char('a'.code), KeyModifiers.NONE, KeyEventType.RELEASE),
        keyOf(KeyCode.Char('a'.code), KeyModifiers.NONE, KeyEventType.REPEAT),
        keyOf(KeyCode.Char('a'.code), KeyModifiers.NONE, KeyEventType.PRESS),
        keyOf(KeyCode.Char('a'.code), KeyModifiers.NONE),
        keyOf(KeyCode.Char('a'.code), KeyModifiers.NONE),
        keyOf(KeyCode.Char('a'.code), KeyModifiers(shift = true)),
        keyOf(KeyCode.Char('a'.code), KeyModifiers(meta = true)),
        keyOf(KeyCode.Char('a'.code), KeyModifiers(meta = true)),
      )
      .inOrder()
  }

  @Test
  fun feed_kittyCsiUFunctionalAndPuaKeys_decodesKeypadAndIgnoresOtherPua() {
    val stream =
      "\u001B[9u\u001B[13u\u001B[27u\u001B[127u" +
        "\u001B[57399u\u001B[57408u\u001B[57409u\u001B[57410u\u001B[57411u" +
        "\u001B[57412u\u001B[57413u\u001B[57414u\u001B[57415u\u001B[57416u" +
        "\u001B[57417u\u001B[57418u\u001B[57419u\u001B[57420u" +
        "\u001B[57421u\u001B[57422u\u001B[57423u\u001B[57424u" +
        "\u001B[57425;5:3u\u001B[57426u" +
        // PUA boundary neighbors just outside 57358..57454 remain valid KeyCode.Char values.
        "\u001B[57357u\u001B[57455u" +
        // Negative controls: modifier-only, F13, CapsLock, media keys in PUA 57358..57454.
        "\u001B[57358u\u001B[57376u\u001B[57427u\u001B[57428u\u001B[57441u\u001B[57454u"
    assertThat(feedUtf8(stream))
      .containsExactly(
        keyOf(KeyCode.Tab),
        keyOf(KeyCode.Enter),
        keyOf(KeyCode.Escape),
        keyOf(KeyCode.Backspace),
        keyOf(KeyCode.Char('0'.code)),
        keyOf(KeyCode.Char('9'.code)),
        keyOf(KeyCode.Char('.'.code)),
        keyOf(KeyCode.Char('/'.code)),
        keyOf(KeyCode.Char('*'.code)),
        keyOf(KeyCode.Char('-'.code)),
        keyOf(KeyCode.Char('+'.code)),
        keyOf(KeyCode.Enter),
        keyOf(KeyCode.Char('='.code)),
        keyOf(KeyCode.Char(','.code)),
        keyOf(KeyCode.Left),
        keyOf(KeyCode.Right),
        keyOf(KeyCode.Up),
        keyOf(KeyCode.Down),
        keyOf(KeyCode.PageUp),
        keyOf(KeyCode.PageDown),
        keyOf(KeyCode.Home),
        keyOf(KeyCode.End),
        TerminalEvent.SpecialKeyEvent(
          SpecialKey.INSERT,
          KeyModifiers(ctrl = true),
          KeyEventType.RELEASE,
        ),
        keyOf(KeyCode.Delete),
        keyOf(KeyCode.Char(57_357)),
        keyOf(KeyCode.Char(57_455)),
      )
      .inOrder()
  }

  @Test
  fun feed_kittyCsiUCommandChordsWithTextAndShifted_prefersBaseKeyCode() {
    val stream =
      "\u001B[99:67;6;67u" + // Ctrl+Shift+c with textField 'C' -> 'c'
        "\u001B[97:65;4;65u" + // Alt+Shift+a with textField 'A' -> 'a'
        "\u001B[97:65;4u" + // Alt+Shift+a with shifted 'A' -> 'a'
        "\u001B[97;3;65u" + // Alt+a with textField 'A' -> 'a'
        "\u001B[97:65;10;65u" + // Meta+Shift+a with textField 'A' -> 'a'
        "\u001B[97:65;10u" + // Meta+Shift+a with shifted 'A' -> 'a'
        "\u001B[97;9;65u" // Meta+a with textField 'A' -> 'a'
    assertThat(feedUtf8(stream))
      .containsExactly(
        keyOf(KeyCode.Char('c'.code), KeyModifiers(shift = true, ctrl = true)),
        keyOf(KeyCode.Char('a'.code), KeyModifiers(shift = true, alt = true)),
        keyOf(KeyCode.Char('a'.code), KeyModifiers(shift = true, alt = true)),
        keyOf(KeyCode.Char('a'.code), KeyModifiers(alt = true)),
        keyOf(KeyCode.Char('a'.code), KeyModifiers(shift = true, meta = true)),
        keyOf(KeyCode.Char('a'.code), KeyModifiers(shift = true, meta = true)),
        keyOf(KeyCode.Char('a'.code), KeyModifiers(meta = true)),
      )
      .inOrder()
  }

  @Test
  fun feed_kittyCsiUInvalidTextAndShiftedScalars_filtersControlsAndFallsBack() {
    // Negative controls: surrogate, out-of-range, C0, DEL, and C1 scalars in textField emit none.
    val invalidText =
      "\u001B[97;1;55296u\u001B[97;1;1114112u\u001B[97;1;0u" +
        "\u001B[97;1;10u\u001B[97;1;127u\u001B[97;1;159u"
    assertThat(feedUtf8(invalidText)).isEmpty()

    val stream =
      "\u001B[0;1;10:97:55296:127:98u" + // Mixed textField keeps only printable 'a', 'b'
        "\u001B[97:55296;2u" + // Surrogate shiftedCp falls back safely to 'a' + Shift
        "\u001B[97:10;2u" + // Control shiftedCp falls back safely to 'a' + Shift
        "\u001B[97;1;u" // Empty 3rd Kitty text parameter decodes base key 'a'
    assertThat(feedUtf8(stream))
      .containsExactly(
        keyOf(KeyCode.Char('a'.code)),
        keyOf(KeyCode.Char('b'.code)),
        keyOf(KeyCode.Char('a'.code), KeyModifiers(shift = true)),
        keyOf(KeyCode.Char('a'.code), KeyModifiers(shift = true)),
        keyOf(KeyCode.Char('a'.code)),
      )
      .inOrder()
  }

  @Test
  fun feed_kittyCsiUMalformedAndQueryResponses_ignoresInvalidWithoutThrowing() {
    val invalid =
      "\u001B[?1u" + // Kitty keyboard query response
        "\u001B[u" + // empty params
        "\u001B[55296u" + // UTF-16 lead surrogate U+D800
        "\u001B[57343u" + // UTF-16 trail surrogate U+DFFF
        "\u001B[1114112u" + // > U+10FFFF
        "\u001B[9999999999u" + // Int overflow
        "\u001B[97;1:4u" + // invalid event type
        "\u001B[97;0u" + // invalid modifier 0
        "\u001B[97;1;9999999999u" + // text overflow
        "\u001B[97;1;97:u" + // empty text subpart
        "\u001B[97:9999999999;2u" + // shifted overflow
        "\u001B[97::9999999999;1u" + // base overflow
        "\u001B[97:65:97:1u" + // too many key subparts
        "\u001B[97;1;97;1u" + // too many semicolon parts
        "\u001B[0u\u001B[8u\u001B[10u\u001B[31u\u001B[128u\u001B[159u" // non-printable controls
    assertThat(feedUtf8(invalid)).isEmpty()
  }

  @Test
  fun feed_sgrMousePressReleaseAndClamp_decodesButtonsModifiersAndCoordinates() {
    val stream =
      "\u001B[<0;1;1M" + // Left press at (0,0)
        "\u001B[<1;10;20M" + // Middle press at (9,19)
        "\u001B[<2;5;6M" + // Right press at (4,5)
        "\u001B[<3;5;6M" + // Legacy buttonless release on M
        "\u001B[<0;1;1m" + // Left release
        "\u001B[<1;10;20m" + // Middle release
        "\u001B[<2;5;6m" + // Right release
        "\u001B[<3;5;6m" + // Buttonless release on m
        "\u001B[<28;0;0M" // Shift+Alt+Ctrl Left press clamped (0,0) -> (0,0)
    assertThat(feedUtf8(stream))
      .containsExactly(
        TerminalEvent.Input(TerminalInputEvent.Pointer(PointerKind.DOWN, 0, 0, MouseButton.LEFT)),
        TerminalEvent.Input(
          TerminalInputEvent.Pointer(PointerKind.DOWN, 9, 19, MouseButton.MIDDLE),
        ),
        TerminalEvent.Input(TerminalInputEvent.Pointer(PointerKind.DOWN, 4, 5, MouseButton.RIGHT)),
        TerminalEvent.Input(TerminalInputEvent.Pointer(PointerKind.UP, 4, 5, MouseButton.NONE)),
        TerminalEvent.Input(TerminalInputEvent.Pointer(PointerKind.UP, 0, 0, MouseButton.LEFT)),
        TerminalEvent.Input(TerminalInputEvent.Pointer(PointerKind.UP, 9, 19, MouseButton.MIDDLE)),
        TerminalEvent.Input(TerminalInputEvent.Pointer(PointerKind.UP, 4, 5, MouseButton.RIGHT)),
        TerminalEvent.Input(TerminalInputEvent.Pointer(PointerKind.UP, 4, 5, MouseButton.NONE)),
        TerminalEvent.Input(
          TerminalInputEvent.Pointer(
            kind = PointerKind.DOWN,
            col = 0,
            row = 0,
            button = MouseButton.LEFT,
            modifiers = KeyModifiers(shift = true, alt = true, ctrl = true),
          ),
        ),
      )
      .inOrder()
  }

  @Test
  fun feed_sgrMouseMotionAndWheel_decodesDragHoverAndVerticalScroll() {
    val stream =
      "\u001B[<32;4;5M" + // Left drag
        "\u001B[<33;4;5M" + // Middle drag
        "\u001B[<34;4;5M" + // Right drag
        "\u001B[<35;4;5M" + // Passive hover
        "\u001B[<64;2;3M" + // Wheel up -> -1
        "\u001B[<65;2;3M" + // Wheel down -> +1
        "\u001B[<68;2;3M" + // Shift + wheel up
        "\u001B[<73;2;3M" + // Alt + wheel down
        "\u001B[<80;2;3M" // Ctrl + wheel up
    assertThat(feedUtf8(stream))
      .containsExactly(
        TerminalEvent.Input(TerminalInputEvent.Pointer(PointerKind.MOVE, 3, 4, MouseButton.LEFT)),
        TerminalEvent.Input(TerminalInputEvent.Pointer(PointerKind.MOVE, 3, 4, MouseButton.MIDDLE)),
        TerminalEvent.Input(TerminalInputEvent.Pointer(PointerKind.MOVE, 3, 4, MouseButton.RIGHT)),
        TerminalEvent.Input(TerminalInputEvent.Pointer(PointerKind.MOVE, 3, 4, MouseButton.NONE)),
        TerminalEvent.Input(
          TerminalInputEvent.Pointer(PointerKind.SCROLL, 1, 2, MouseButton.NONE, scrollDeltaY = -1),
        ),
        TerminalEvent.Input(
          TerminalInputEvent.Pointer(PointerKind.SCROLL, 1, 2, MouseButton.NONE, scrollDeltaY = 1),
        ),
        TerminalEvent.Input(
          TerminalInputEvent.Pointer(
            PointerKind.SCROLL,
            1,
            2,
            MouseButton.NONE,
            KeyModifiers(shift = true),
            scrollDeltaY = -1,
          ),
        ),
        TerminalEvent.Input(
          TerminalInputEvent.Pointer(
            PointerKind.SCROLL,
            1,
            2,
            MouseButton.NONE,
            KeyModifiers(alt = true),
            scrollDeltaY = 1,
          ),
        ),
        TerminalEvent.Input(
          TerminalInputEvent.Pointer(
            PointerKind.SCROLL,
            1,
            2,
            MouseButton.NONE,
            KeyModifiers(ctrl = true),
            scrollDeltaY = -1,
          ),
        ),
      )
      .inOrder()
  }

  @Test
  fun feed_sgrMouseMalformedAndUnsupportedBits_ignoresInvalidReports() {
    val invalid =
      "\u001B[<66;2;3M" + // Wheel left
        "\u001B[<67;2;3M" + // Wheel right
        "\u001B[<64;2;3m" + // Wheel with 'm'
        "\u001B[<96;2;3M" + // Wheel + motion bits combined
        "\u001B[<32;2;3m" + // Motion with 'm'
        "\u001B[<128;2;3M" + // Extra high button bit 128
        "\u001B[<0;2M" + // Too few params
        "\u001B[<0;2;3;4M" + // Too many params
        "\u001B[<0;;3M" + // Empty param
        "\u001B[<0:1;2;3M" + // Colon inside param
        "\u001B[<0;9999999999;3M" + // Coordinate overflow
        "\u001B[<0;-1;3M" // Negative coordinate
    assertThat(feedUtf8(invalid)).isEmpty()
  }

  @Test
  fun feed_mode2031ThemeNotifications_decodesDarkLightAndIgnoresInvalid() {
    val stream =
      "\u001B[?997;1n\u001B[?997;2n" +
        // Negative controls: invalid polarity, missing '?', wrong tag, extra param.
        "\u001B[?997;3n\u001B[997;1n\u001B[?996;1n\u001B[?997;1;0n"
    assertThat(feedUtf8(stream))
      .containsExactly(
        TerminalEvent.ThemeChanged(TerminalTheme.DARK),
        TerminalEvent.ThemeChanged(TerminalTheme.LIGHT),
      )
      .inOrder()
  }

  @Test
  fun feed_mode2048InBandResize_decodesRowsColsPixelsAndRejectsInvalid() {
    val valid = "\u001B[48;24;80;768;1280t\u001B[48;30;100;0;0t\u001B[48;40;120t"
    assertThat(feedUtf8(valid))
      .containsExactly(
        TerminalEvent.Resize(TerminalSize(80, 24), pixelWidth = 1280, pixelHeight = 768),
        TerminalEvent.Resize(TerminalSize(100, 30)),
        TerminalEvent.Resize(TerminalSize(120, 40)),
      )
      .inOrder()

    // Negative controls: zero/overflow cell dims, unpaired pixels, pixel overflow, probe CSI 4t.
    val invalid =
      "\u001B[48;0;80;768;1280t\u001B[48;24;0;768;1280t\u001B[48;65536;80t\u001B[48;24;65536t" +
        "\u001B[48;24;80;768;0t\u001B[48;24;80;0;1280t\u001B[48;24;80;65536;1280t" +
        "\u001B[48;24;80;768;65536t\u001B[4;768;1280t\u001B[48;24;80;768t"
    assertThat(feedUtf8(invalid)).isEmpty()
  }

  @Test
  fun feed_focusTrackingSequences_decodesFocusInOutAndRejectsParameterized() {
    val stream = "\u001B[I\u001B[O\u001B[1I\u001B[1O\u001B[?I"
    assertThat(feedUtf8(stream))
      .containsExactly(TerminalEvent.FocusChanged(true), TerminalEvent.FocusChanged(false))
      .inOrder()
  }

  private fun feedUtf8(stream: String): List<TerminalEvent> =
    VtInputParser().feed(stream.toByteArray(StandardCharsets.UTF_8))

  private fun keyOf(
    code: KeyCode,
    modifiers: KeyModifiers = KeyModifiers.NONE,
    type: KeyEventType = KeyEventType.PRESS,
  ): TerminalEvent.Input = TerminalEvent.Input(TerminalInputEvent.Key(code, modifiers, type))
}
