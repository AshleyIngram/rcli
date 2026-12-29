package codes.ingram.rcli.tty

import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.KeyModifiers
import codes.ingram.rcli.core.events.TerminalInputEvent
import com.google.common.truth.Truth.assertThat
import java.nio.charset.StandardCharsets
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class VtInputParserTest {
  @Test
  fun constructor_nonPositiveMaxPasteBytes_throwsIllegalArgument() {
    assertFailsWith<IllegalArgumentException> { VtInputParser(maxPasteBytes = 0) }
    assertFailsWith<IllegalArgumentException> { VtInputParser(maxPasteBytes = -16) }
  }

  @Test
  fun feed_invalidByteOrSliceRange_throwsIllegalArgument() {
    val parser = VtInputParser()
    val out = mutableListOf<TerminalEvent>()
    assertFailsWith<IllegalArgumentException> { parser.feed(-1, out) }
    assertFailsWith<IllegalArgumentException> { parser.feed(-2, out) }
    assertFailsWith<IllegalArgumentException> { parser.feed(256, out) }

    val data = "abcd".toByteArray(StandardCharsets.UTF_8)
    assertFailsWith<IllegalArgumentException> { parser.feed(data, offset = -1, length = 1) }
    assertFailsWith<IllegalArgumentException> { parser.feed(data, offset = 0, length = -1) }
    assertFailsWith<IllegalArgumentException> { parser.feed(data, offset = 3, length = 2) }

    // Positive control: valid sub-slice decodes only the requested range.
    assertThat(parser.feed(data, offset = 1, length = 2))
      .containsExactly(keyOf(KeyCode.Char('b'.code)), keyOf(KeyCode.Char('c'.code)))
      .inOrder()
  }

  @Test
  fun feed_printableAsciiAndC0Controls_mapsAllControlChordsAndSpecials() {
    val parser = VtInputParser()
    val bytes =
      byteArrayOf(
        0x00, // Ctrl+Space
        0x01, // Ctrl+a
        0x03, // Ctrl+c (raw mode interrupt byte)
        0x04, // Ctrl+d
        0x08, // BS -> Backspace
        0x09, // HT -> Tab
        0x0A, // LF -> Enter
        0x0D, // CR -> Enter
        0x11, // Ctrl+q
        0x18, // CAN in GROUND -> Ctrl+x
        0x1A, // SUB in GROUND -> Ctrl+z
        0x1C, // FS -> Ctrl+\
        0x1D, // GS -> Ctrl+]
        0x1E, // RS -> Ctrl+^
        0x1F, // US -> Ctrl+_
        'A'.code.toByte(),
        0x7F, // DEL -> Backspace
      )
    val ctrl = KeyModifiers(ctrl = true)
    assertThat(parser.feed(bytes))
      .containsExactly(
        keyOf(KeyCode.Char(' '.code), ctrl),
        keyOf(KeyCode.Char('a'.code), ctrl),
        keyOf(KeyCode.Char('c'.code), ctrl),
        keyOf(KeyCode.Char('d'.code), ctrl),
        keyOf(KeyCode.Backspace),
        keyOf(KeyCode.Tab),
        keyOf(KeyCode.Enter),
        keyOf(KeyCode.Enter),
        keyOf(KeyCode.Char('q'.code), ctrl),
        keyOf(KeyCode.Char('x'.code), ctrl),
        keyOf(KeyCode.Char('z'.code), ctrl),
        keyOf(KeyCode.Char('\\'.code), ctrl),
        keyOf(KeyCode.Char(']'.code), ctrl),
        keyOf(KeyCode.Char('^'.code), ctrl),
        keyOf(KeyCode.Char('_'.code), ctrl),
        keyOf(KeyCode.Char('A'.code)),
        keyOf(KeyCode.Backspace),
      )
      .inOrder()
  }

  @Test
  fun flushPendingEscape_loneAndRepeatedEsc_emitsEscapeAndPreservesFollowingCsi() {
    val capturedCsi = mutableListOf<String>()
    val parser =
      VtInputParser(
        maxPasteBytes = VtInputParser.DEFAULT_MAX_PASTE_BYTES,
        onCsi = { prefix, params, inter, final, _ ->
          capturedCsi.add("$prefix|$params|$inter|$final")
        },
        onSs3 = null,
      )
    val out = mutableListOf<TerminalEvent>()

    // Negative control: flushing with no pending escape is a no-op.
    assertThat(parser.hasPendingEscape).isFalse()
    parser.flushPendingEscape(out)
    assertThat(out).isEmpty()

    // Lone ESC stays pending until flushed, and second flush is idempotent.
    parser.feed(0x1B, out)
    assertThat(parser.hasPendingEscape).isTrue()
    assertThat(out).isEmpty()
    parser.flushPendingEscape(out)
    assertThat(parser.hasPendingEscape).isFalse()
    assertThat(out).containsExactly(keyOf(KeyCode.Escape))
    parser.flushPendingEscape(out)
    assertThat(out).hasSize(1)

    // ESC ESC [ A emits first Escape immediately and routes second ESC [ A to CSI.
    out.clear()
    val seqEvents = parser.feed("\u001B\u001B[A".toByteArray(StandardCharsets.UTF_8))
    assertThat(parser.hasPendingEscape).isFalse()
    assertThat(seqEvents).containsExactly(keyOf(KeyCode.Escape))
    assertThat(capturedCsi).containsExactly("\u0000|||A")
  }

  @Test
  fun feed_altModifiedAsciiC0AndInvalidHighByte_setsAltOrFallsBackToEscape() {
    val parser = VtInputParser()
    val alt = KeyModifiers(alt = true)
    val ctrlAlt = KeyModifiers(ctrl = true, alt = true)
    val bytes =
      byteArrayOf(
        0x1B,
        'a'.code.toByte(),
        0x1B,
        0x7F,
        0x1B,
        0x0D,
        0x1B,
        0x09,
        0x1B,
        0x03,
        0x1B,
        0x80.toByte(), // invalid UTF-8 lead after ESC -> emit Escape, drop 0x80
        0x1B,
        0xFF.toByte(), // invalid byte after ESC -> emit Escape, drop 0xFF
      )
    assertThat(parser.feed(bytes))
      .containsExactly(
        keyOf(KeyCode.Char('a'.code), alt),
        keyOf(KeyCode.Backspace, alt),
        keyOf(KeyCode.Enter, alt),
        keyOf(KeyCode.Tab, alt),
        keyOf(KeyCode.Char('c'.code), ctrlAlt),
        keyOf(KeyCode.Escape),
        keyOf(KeyCode.Escape),
      )
      .inOrder()
  }

  @Test
  fun feed_validMultiByteUtf8AndAltUtf8_decodesAllScalarLengths() {
    val parser = VtInputParser()
    val text = "\u00A0é€漢\uD83D\uDE80\u001Bé\u001B\uD83D\uDE80"
    val out = mutableListOf<TerminalEvent>()
    // Feed byte-by-byte to verify streaming multi-byte state transitions.
    for (b in text.toByteArray(StandardCharsets.UTF_8)) {
      parser.feed(b.toInt() and 0xFF, out)
    }
    val alt = KeyModifiers(alt = true)
    assertThat(out)
      .containsExactly(
        keyOf(KeyCode.Char(0x00A0)),
        keyOf(KeyCode.Char('é'.code)),
        keyOf(KeyCode.Char('€'.code)),
        keyOf(KeyCode.Char('漢'.code)),
        keyOf(KeyCode.Char(0x1F680)),
        keyOf(KeyCode.Char('é'.code), alt),
        keyOf(KeyCode.Char(0x1F680), alt),
      )
      .inOrder()
  }

  @Test
  fun feed_malformedUtf8Sequences_dropsInvalidAndReprocessesFollowupWithoutStalling() {
    val parser = VtInputParser()
    val bytes =
      byteArrayOf(
        0xC0.toByte(),
        0xAF.toByte(), // overlong 2-byte '/'
        0xC1.toByte(),
        0xBF.toByte(), // overlong 2-byte DEL
        0xE0.toByte(),
        0x80.toByte(),
        0xAF.toByte(), // overlong 3-byte
        0xF0.toByte(),
        0x80.toByte(),
        0x80.toByte(),
        0xAF.toByte(), // overlong 4-byte
        0xED.toByte(),
        0xA0.toByte(),
        0x80.toByte(), // UTF-16 lead surrogate U+D800
        0xED.toByte(),
        0xBF.toByte(),
        0xBF.toByte(), // UTF-16 trail surrogate U+DFFF
        0xF4.toByte(),
        0x90.toByte(),
        0x80.toByte(),
        0x80.toByte(), // > U+10FFFF
        0xF5.toByte(),
        0x80.toByte(),
        0x80.toByte(),
        0x80.toByte(), // > U+10FFFF
        0xC2.toByte(),
        0x80.toByte(), // decoded C1 control U+0080 -> dropped
        0xC2.toByte(),
        0x9F.toByte(), // decoded C1 control U+009F -> dropped
        0x80.toByte(), // stray continuation
        0xC3.toByte(),
        'a'.code.toByte(), // truncated 2-byte -> re-processes 'a'
        0x1B,
        0xC3.toByte(),
        'b'.code.toByte(), // truncated Alt+UTF-8 -> 'b' without alt!
        0xC3.toByte(),
        0x1B,
        'c'.code.toByte(), // truncated UTF-8 followed by Alt+c
      )
    assertThat(parser.feed(bytes))
      .containsExactly(
        keyOf(KeyCode.Char('a'.code)),
        keyOf(KeyCode.Char('b'.code)),
        keyOf(KeyCode.Char('c'.code), KeyModifiers(alt = true)),
      )
      .inOrder()
  }

  @Test
  fun feed_eightBitC1RangeBytes_neverActAsEscapeIntroducers() {
    val csiCalls = mutableListOf<Char>()
    val ss3Calls = mutableListOf<Char>()
    val parser =
      VtInputParser(
        maxPasteBytes = VtInputParser.DEFAULT_MAX_PASTE_BYTES,
        onCsi = { _, _, _, final, _ -> csiCalls.add(final) },
        onSs3 = { final, _, _ -> ss3Calls.add(final) },
      )
    // 0x9B (8-bit CSI), 0x8F (8-bit SS3), 0x9D (8-bit OSC) must be dropped as invalid UTF-8 bytes.
    val bytes =
      byteArrayOf(
        0x9B.toByte(),
        'A'.code.toByte(),
        0x8F.toByte(),
        'P'.code.toByte(),
        0x9D.toByte(),
        'x'.code.toByte(),
      )
    assertThat(parser.feed(bytes))
      .containsExactly(
        keyOf(KeyCode.Char('A'.code)),
        keyOf(KeyCode.Char('P'.code)),
        keyOf(KeyCode.Char('x'.code)),
      )
      .inOrder()
    assertThat(csiCalls).isEmpty()
    assertThat(ss3Calls).isEmpty()
  }

  @Test
  fun feed_bracketedPasteWithUtf8AndEmbeddedControls_emitsVerbatimPayload() {
    val parser = VtInputParser()
    val payload = "Hello 🚀\r\n\u001Bx\u0018\u001A"
    val stream = "\u001B[201~\u001B[200~$payload\u001B[201~\u001B[200~\u001B[201~q"
    assertThat(parser.feed(stream.toByteArray(StandardCharsets.UTF_8)))
      .containsExactly(
        TerminalEvent.Paste(payload),
        TerminalEvent.Paste(""),
        keyOf(KeyCode.Char('q'.code)),
      )
      .inOrder()
  }

  @Test
  fun feed_nearMissPasteOpeners_dispatchToCsiWithoutEnteringPaste() {
    val csiCalls = mutableListOf<String>()
    val parser =
      VtInputParser(
        maxPasteBytes = VtInputParser.DEFAULT_MAX_PASTE_BYTES,
        onCsi = { prefix, params, inter, final, _ ->
          csiCalls.add("$prefix|$params|$inter|$final")
        },
        onSs3 = null,
      )
    val stream = "\u001B[?200~a\u001B[1200~a\u001B[200;1~a\u001B[200\$~a"
    val keyA = keyOf(KeyCode.Char('a'.code))
    assertThat(parser.feed(stream.toByteArray(StandardCharsets.UTF_8)))
      .containsExactly(keyA, keyA, keyA, keyA)
      .inOrder()
    assertThat(csiCalls)
      .containsExactly("?|200||~", "\u0000|1200||~", "\u0000|200;1||~", "\u0000|200|$|~")
      .inOrder()
  }

  @Test
  fun feed_bracketedPasteWithOverlappingEndSentinels_matchesExactSuffix() {
    val parser = VtInputParser()
    val prefixes = listOf("\u001B", "\u001B[", "\u001B[2", "\u001B[20", "\u001B[201", "\u001B[201x")
    val stream = prefixes.joinToString(separator = "") { "\u001B[200~$it\u001B[201~" }
    val events = parser.feed(stream.toByteArray(StandardCharsets.UTF_8))
    assertThat(events).containsExactlyElementsIn(prefixes.map(TerminalEvent::Paste)).inOrder()

    // Overlap hitting maxPasteBytes during partial-prefix flush enforces cap without injection.
    val capped = VtInputParser(maxPasteBytes = 3)
    assertThat(
        capped.feed("\u001B[200~a\u001B[201\u001B[201~z".toByteArray(StandardCharsets.UTF_8)),
      )
      .containsExactly(TerminalEvent.Paste("a\u001B["), keyOf(KeyCode.Char('z'.code)))
      .inOrder()
  }

  @Test
  fun feed_bracketedPasteOverflow_drainsUntilEndWithoutInjectionAndTrimsIncompleteUtf8() {
    // "ab🚀" is 6 bytes (2 ASCII + 4-byte emoji). Cap at 4 bytes -> trims incomplete 🚀 to "ab".
    val parser = VtInputParser(maxPasteBytes = 4)
    val injected = "\u001B[200~ab\uD83D\uDE80rm -rf\r\nq\u001B[201~z"
    assertThat(parser.feed(injected.toByteArray(StandardCharsets.UTF_8)))
      .containsExactly(TerminalEvent.Paste("ab"), keyOf(KeyCode.Char('z'.code)))
      .inOrder()

    // Exact multi-byte boundary: "aé" is 3 bytes; overflow at cap=3 preserves full "aé".
    val exactCapParser = VtInputParser(maxPasteBytes = 3)
    assertThat(
        exactCapParser.feed("\u001B[200~aéEXTRA\u001B[201~".toByteArray(StandardCharsets.UTF_8)),
      )
      .containsExactly(TerminalEvent.Paste("aé"))

    // 2-byte 'é' cut at 1 byte (cap=2) and 3-byte '€' cut at 1 byte (cap=2) & 2 bytes (cap=3).
    val cap2 = VtInputParser(maxPasteBytes = 2)
    assertThat(cap2.feed("\u001B[200~aéEXTRA\u001B[201~".toByteArray(StandardCharsets.UTF_8)))
      .containsExactly(TerminalEvent.Paste("a"))
    assertThat(cap2.feed("\u001B[200~a€EXTRA\u001B[201~".toByteArray(StandardCharsets.UTF_8)))
      .containsExactly(TerminalEvent.Paste("a"))
    assertThat(
        exactCapParser.feed("\u001B[200~a€EXTRA\u001B[201~".toByteArray(StandardCharsets.UTF_8)),
      )
      .containsExactly(TerminalEvent.Paste("a"))

    // Index-0 multi-byte truncation: cap=1 on 2-byte 'é' and 4-byte '🚀' trims to "".
    val cap1 = VtInputParser(maxPasteBytes = 1)
    assertThat(
        cap1.feed(
          "\u001B[200~é\u001B[201~\u001B[200~\uD83D\uDE80\u001B[201~"
            .toByteArray(StandardCharsets.UTF_8),
        ),
      )
      .containsExactly(TerminalEvent.Paste(""), TerminalEvent.Paste(""))
      .inOrder()
  }

  @Test
  fun flushEof_pendingEscapeOrPaste_emitsPendingContentAndResetsToGround() {
    val parser = VtInputParser()
    val out = mutableListOf<TerminalEvent>()

    // Pending ESC flushes to Escape.
    parser.feed(0x1B, out)
    parser.flushEof(out)
    assertThat(out).containsExactly(keyOf(KeyCode.Escape))
    assertThat(parser.hasPendingEscape).isFalse()

    // Non-empty unterminated paste (including partial ESC [ match) flushes content.
    out.clear()
    out.addAll(parser.feed("\u001B[200~hi\u001B[".toByteArray(StandardCharsets.UTF_8)))
    assertThat(out).isEmpty()
    parser.flushEof(out)
    assertThat(out).containsExactly(TerminalEvent.Paste("hi\u001B["))

    // Negative control: empty unterminated paste emits nothing and resets cleanly.
    out.clear()
    parser.feed("\u001B[200~".toByteArray(StandardCharsets.UTF_8))
    parser.flushEof(out)
    assertThat(out).isEmpty()
    assertThat(parser.feed("ok".toByteArray(StandardCharsets.UTF_8)))
      .containsExactly(keyOf(KeyCode.Char('o'.code)), keyOf(KeyCode.Char('k'.code)))
      .inOrder()
  }

  @Test
  fun feed_ignoredControlStrings_skipsOscDcsApcPmSosWithExactTerminators() {
    val parser = VtInputParser()
    val hugeOsc = "\u001B]0;" + "x".repeat(32_768) + "\u0007"
    val oscSt = "\u001B]52;c;ZGF0YQ==\u001B\\"
    // Negative control: BEL inside APC/DCS/PM/SOS must NOT prematurely end the string!
    val apcWithBel = "\u001B_Gi=1;OK\u0007IGNORED\u001B\\"
    val dcsWithBel = "\u001BP+r123\u0007IGNORED\u001B\\"
    val pm = "\u001B^private\u001B\\"
    val sos = "\u001BXstart\u001B\\"
    val stream = hugeOsc + oscSt + apcWithBel + dcsWithBel + pm + sos + "k"
    assertThat(parser.feed(stream.toByteArray(StandardCharsets.UTF_8)))
      .containsExactly(keyOf(KeyCode.Char('k'.code)))
  }

  @Test
  fun feed_ignoredControlStringAborts_handlesCanSubAndRepeatedEscWithoutDoubleEsc() {
    val parser = VtInputParser()
    val canAbort = "\u001B]0;stuck\u0018a"
    val subAbort = "\u001BPstuck\u001Ab"
    val escIntoPaste = "\u001B]0;title\u001B[200~p\u001B[201~"
    assertThat(
        parser.feed((canAbort + subAbort + escIntoPaste).toByteArray(StandardCharsets.UTF_8)),
      )
      .containsExactly(
        keyOf(KeyCode.Char('a'.code)),
        keyOf(KeyCode.Char('b'.code)),
        TerminalEvent.Paste("p"),
      )
      .inOrder()

    // Repeated ESC inside OSC enters pending-escape state and flushes to a single Escape.
    val out = mutableListOf<TerminalEvent>()
    out.addAll(parser.feed("\u001B]0;title\u001B\u001B".toByteArray(StandardCharsets.UTF_8)))
    assertThat(out).isEmpty()
    assertThat(parser.hasPendingEscape).isTrue()
    parser.flushPendingEscape(out)
    assertThat(out).containsExactly(keyOf(KeyCode.Escape))
    assertThat(parser.hasPendingEscape).isFalse()
  }

  @Test
  fun feed_controlStringMultiEscTerminators_avoidsPhantomEventsAndHandlesFollowups() {
    val csiCalls = mutableListOf<String>()
    val parser =
      VtInputParser(
        maxPasteBytes = VtInputParser.DEFAULT_MAX_PASTE_BYTES,
        onCsi = { prefix, params, inter, final, _ ->
          csiCalls.add("$prefix|$params|$inter|$final")
        },
        onSs3 = null,
      )
    val intros = listOf("\u001B]0;t", "\u001BPdcs", "\u001B_apc", "\u001B^pm", "\u001BXsos")
    val keyK = keyOf(KeyCode.Char('k'.code))
    for (intro in intros) {
      assertThat(parser.feed("$intro\u001B\u001B\\k".toByteArray(StandardCharsets.UTF_8)))
        .containsExactly(keyK)
      assertThat(parser.feed("$intro\u001B\u001B\u001B\\k".toByteArray(StandardCharsets.UTF_8)))
        .containsExactly(keyK)
    }

    // Single trailing ESC stays in ST_SKIP_ESC (not pending) so split ST completes cleanly.
    val out = mutableListOf<TerminalEvent>()
    out.addAll(parser.feed("\u001B]0;title\u001B".toByteArray(StandardCharsets.UTF_8)))
    assertThat(parser.hasPendingEscape).isFalse()
    parser.flushPendingEscape(out)
    assertThat(out).isEmpty()
    assertThat(parser.feed("\\k".toByteArray(StandardCharsets.UTF_8))).containsExactly(keyK)

    // Repeated ESC at EOF flushes a single Escape; followed by [A or x delegates cleanly.
    out.addAll(parser.feed("\u001B]0;title\u001B\u001B".toByteArray(StandardCharsets.UTF_8)))
    assertThat(parser.hasPendingEscape).isTrue()
    parser.flushEof(out)
    assertThat(out).containsExactly(keyOf(KeyCode.Escape))
    assertThat(parser.hasPendingEscape).isFalse()

    assertThat(parser.feed("\u001B]0;title\u001B\u001B[A".toByteArray(StandardCharsets.UTF_8)))
      .isEmpty()
    assertThat(csiCalls).containsExactly("\u0000|||A")
    assertThat(parser.feed("\u001B]0;title\u001B\u001Bx".toByteArray(StandardCharsets.UTF_8)))
      .containsExactly(keyOf(KeyCode.Char('x'.code), KeyModifiers(alt = true)))
  }

  @Test
  fun feed_csiFramingAndDoSOverflow_accepts256BytesAndDrainsOverflowUntilFinal() {
    val dispatched = mutableListOf<String>()
    val parser =
      VtInputParser(
        maxPasteBytes = VtInputParser.DEFAULT_MAX_PASTE_BYTES,
        onCsi = { prefix, params, inter, final, _ ->
          dispatched.add("$prefix|$params|$inter|$final")
        },
        onSs3 = null,
      )

    // Exact boundary: 1 prefix + 254 params + 1 intermediate = 256 bytes -> accepted.
    val exact256 = "\u001B[?" + "1".repeat(254) + "\$y"
    assertThat(parser.feed(exact256.toByteArray(StandardCharsets.UTF_8))).isEmpty()
    assertThat(dispatched).containsExactly("?|${"1".repeat(254)}|\$|y")

    // Overflow: 257 payload bytes -> drained until final 'm', tail never leaks into GROUND!
    dispatched.clear()
    val overflow257 = "\u001B[" + "1".repeat(257) + "mk"
    assertThat(parser.feed(overflow257.toByteArray(StandardCharsets.UTF_8)))
      .containsExactly(keyOf(KeyCode.Char('k'.code)))
    assertThat(dispatched).isEmpty()

    // Invalid syntax: param after intermediate or second prefix byte -> dropped cleanly.
    assertThat(parser.feed("\u001B[1\$2m\u001B[?1?mk".toByteArray(StandardCharsets.UTF_8)))
      .containsExactly(keyOf(KeyCode.Char('k'.code)))
    assertThat(dispatched).isEmpty()
  }

  @Test
  fun feed_csiAndSs3MidSequenceAborts_handlesCanSubCtrlCEscAndSs3Modifiers() {
    val csiCalls = mutableListOf<String>()
    val ss3Calls = mutableListOf<String>()
    val parser =
      VtInputParser(
        maxPasteBytes = VtInputParser.DEFAULT_MAX_PASTE_BYTES,
        onCsi = { _, params, _, final, _ -> csiCalls.add("$params$final") },
        onSs3 = { final, mod, _ -> ss3Calls.add("$mod:$final") },
      )
    val stream =
      "\u001B[12\u0018" + // CAN aborts CSI silently
        "\u001B[12\u001A" + // SUB aborts CSI silently
        "\u001B[12\u0003" + // Ctrl+C aborts CSI and delivers Ctrl+c
        "\u001B[12\u001B[5~" + // ESC restarts CSI cleanly
        "\u001BO\u0018" + // CAN aborts SS3 silently
        "\u001BO\u0003" + // Ctrl+C aborts SS3 and delivers Ctrl+c
        "\u001BOP\u001BO2Q" // unmodified SS3 P (mod=0) and modified SS3 2Q (mod=2)
    val ctrlC = keyOf(KeyCode.Char('c'.code), KeyModifiers(ctrl = true))
    assertThat(parser.feed(stream.toByteArray(StandardCharsets.UTF_8)))
      .containsExactly(ctrlC, ctrlC)
      .inOrder()
    assertThat(csiCalls).containsExactly("5~")
    assertThat(ss3Calls).containsExactly("0:P", "2:Q").inOrder()
  }

  @Test
  fun feed_csiDelHighBytesAndSs3Aborts_drainsCsiAndAbortsSs3Cleanly() {
    val csiCalls = mutableListOf<String>()
    val ss3Calls = mutableListOf<String>()
    val parser =
      VtInputParser(
        maxPasteBytes = VtInputParser.DEFAULT_MAX_PASTE_BYTES,
        onCsi = { prefix, params, inter, final, _ ->
          csiCalls.add("$prefix|$params|$inter|$final")
        },
        onSs3 = { final, mod, _ -> ss3Calls.add("$mod:$final") },
      )
    val keyK = keyOf(KeyCode.Char('k'.code))

    // 0x7F (DEL) inside CSI is ignored per ECMA-48 without corrupting params or leaking keys.
    assertThat(parser.feed("\u001B[12\u007F34mk".toByteArray(StandardCharsets.UTF_8)))
      .containsExactly(keyK)
    assertThat(csiCalls).containsExactly("\u0000|1234||m")
    csiCalls.clear()

    // High bytes (>= 0x80) inside CSI invalidate and keep draining until final byte (even >256B).
    for (bad in intArrayOf(0x80, 0x9B, 0xFF)) {
      val csi =
        byteArrayOf(
          0x1B,
          '['.code.toByte(),
          '1'.code.toByte(),
          bad.toByte(),
          '3'.code.toByte(),
          'm'.code.toByte(),
          'k'.code.toByte(),
        )
      assertThat(parser.feed(csi)).containsExactly(keyK)
    }
    val overflowPrefix = ("\u001B[" + "1".repeat(258)).toByteArray(StandardCharsets.UTF_8)
    val overflowTail = "34;5mk".toByteArray(StandardCharsets.UTF_8)
    assertThat(parser.feed(overflowPrefix + byteArrayOf(0x80.toByte()) + overflowTail))
      .containsExactly(keyK)
    assertThat(csiCalls).isEmpty()

    // ST_SS3 aborts cleanly on 0x7F, >= 0x80 (including mid-modifier), SUB, and mid-modifier ESC.
    for (bad in intArrayOf(0x7F, 0x80, 0x9B, 0xFF, 0x1A)) {
      val ss3 = byteArrayOf(0x1B, 'O'.code.toByte(), bad.toByte(), 'k'.code.toByte())
      assertThat(parser.feed(ss3)).containsExactly(keyK)
    }
    val midModHigh =
      byteArrayOf(0x1B, 'O'.code.toByte(), '2'.code.toByte(), 0x80.toByte(), 'k'.code.toByte())
    assertThat(parser.feed(midModHigh)).containsExactly(keyK)
    assertThat(parser.feed("\u001BO2\u001Ak".toByteArray(StandardCharsets.UTF_8)))
      .containsExactly(keyK)
    assertThat(parser.feed("\u001BO2\u001B[5~".toByteArray(StandardCharsets.UTF_8))).isEmpty()
    assertThat(ss3Calls).isEmpty()
    assertThat(csiCalls).containsExactly("\u0000|5||~")
  }

  @Test
  fun reset_midEscapeAndMidPaste_clearsAllBufferedState() {
    val parser = VtInputParser()
    parser.feed("\u001B[200~partial".toByteArray(StandardCharsets.UTF_8))
    parser.reset()
    assertThat(parser.hasPendingEscape).isFalse()

    parser.feed(0x1B, mutableListOf())
    assertThat(parser.hasPendingEscape).isTrue()
    parser.reset()
    assertThat(parser.hasPendingEscape).isFalse()

    assertThat(parser.feed("a".toByteArray(StandardCharsets.UTF_8)))
      .containsExactly(keyOf(KeyCode.Char('a'.code)))
  }

  private fun keyOf(
    code: KeyCode,
    modifiers: KeyModifiers = KeyModifiers.NONE,
  ): TerminalEvent.Input = TerminalEvent.Input(TerminalInputEvent.Key(code, modifiers))
}
