package codes.ingram.rcli.tty

import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.TerminalTheme
import com.google.common.truth.Truth.assertThat
import java.nio.charset.StandardCharsets
import org.junit.jupiter.api.Test

class ProbeResponseParserTest {
  @Test
  fun feed_da1VariantsAndNegativeControls_matchesOnlyValidDa1() {
    val validDa1 = listOf("\u001B[?62;c", "\u001B[?62;22c", "\u001B[?c", "\u001B[1;2c")
    for (seq in validDa1) {
      val parser = parse(seq)
      assertThat(parser.da1Received).isTrue()
    }

    val invalidDa1 =
      listOf(
        "\u001B[c",
        "\u001B[;c",
        "\u001B[>0;276;0c",
        "\u001B[=0c",
        "\u001B[?62\$c",
        "\u001B[?62:1c",
      )
    for (seq in invalidDa1) {
      val parser = parse(seq)
      assertThat(parser.da1Received).isFalse()
    }
  }

  @Test
  fun feed_windowOpsHeightBeforeWidth_parsesCellAndWindowPixels() {
    val caps = parse("\u001B[6;32;16t\u001B[4;768;1280t").buildCapabilities(AnsiLevel.TRUECOLOR)
    assertThat(caps.cellPixelHeight).isEqualTo(32)
    assertThat(caps.cellPixelWidth).isEqualTo(16)
    assertThat(caps.windowPixelHeight).isEqualTo(768)
    assertThat(caps.windowPixelWidth).isEqualTo(1280)
  }

  @Test
  fun feed_windowOpsInvalidOrOutOfRange_rejectsEntireReplyWithoutOverwritingValid() {
    val invalidOnly =
      parse(
          "\u001B[6;0;8t" +
            "\u001B[6;16;0t" +
            "\u001B[6;513;8t" +
            "\u001B[6;16;513t" +
            "\u001B[4;65536;800t" +
            "\u001B[4;0;800t" +
            "\u001B[6;999999999999;8t" +
            "\u001B[8;24;80t" +
            "\u001B[6;16t" +
            "\u001B[?6;16;8t" +
            "\u001B[6;16;8\$t",
        )
        .buildCapabilities(AnsiLevel.ANSI256)
    assertThat(invalidOnly.cellPixelWidth).isNull()
    assertThat(invalidOnly.cellPixelHeight).isNull()
    assertThat(invalidOnly.windowPixelWidth).isNull()
    assertThat(invalidOnly.windowPixelHeight).isNull()

    val validThenInvalid =
      parse("\u001B[6;20;10t\u001B[6;0;10t\u001B[4;480;800t\u001B[4;70000;800t")
        .buildCapabilities(AnsiLevel.ANSI256)
    assertThat(validThenInvalid.cellPixelWidth).isEqualTo(10)
    assertThat(validThenInvalid.cellPixelHeight).isEqualTo(20)
    assertThat(validThenInvalid.windowPixelWidth).isEqualTo(800)
    assertThat(validThenInvalid.windowPixelHeight).isEqualTo(480)
  }

  @Test
  fun feed_decrqmAllStatusCodes_appliesExactSemanticsFor2026AndNotifications() {
    fun decrpm(status: Int): TerminalCapabilities =
      parse("\u001B[?2026;$status\$y\u001B[?2031;$status\$y\u001B[?2048;$status\$y")
        .buildCapabilities(AnsiLevel.ANSI256)

    for (status in listOf(0, 4, 5)) {
      val caps = decrpm(status)
      assertThat(caps.synchronizedOutput).isFalse()
      assertThat(caps.themeEvents).isFalse()
      assertThat(caps.inBandResize).isFalse()
    }
    for (status in listOf(1, 2)) {
      val caps = decrpm(status)
      assertThat(caps.synchronizedOutput).isTrue()
      assertThat(caps.themeEvents).isTrue()
      assertThat(caps.inBandResize).isTrue()
    }

    // Permanently set (Pm=3): 2026 cannot toggle h/l so false; 2031/2048 notifications active.
    val permSet = decrpm(3)
    assertThat(permSet.synchronizedOutput).isFalse()
    assertThat(permSet.themeEvents).isTrue()
    assertThat(permSet.inBandResize).isTrue()

    val malformed =
      parse("\u001B[2026;2\$y\u001B[?2031;2y\u001B[?2048\$y\u001B[?2026;2;0\$y")
        .buildCapabilities(AnsiLevel.ANSI256)
    assertThat(malformed.synchronizedOutput).isFalse()
    assertThat(malformed.themeEvents).isFalse()
    assertThat(malformed.inBandResize).isFalse()
  }

  @Test
  fun feed_colorSchemeDsr_parsesDarkLightAndIgnoresMalformed() {
    assertThat(parse("\u001B[?997;1n").buildCapabilities(AnsiLevel.ANSI16).theme)
      .isEqualTo(TerminalTheme.DARK)
    assertThat(parse("\u001B[?997;2n").buildCapabilities(AnsiLevel.ANSI16).theme)
      .isEqualTo(TerminalTheme.LIGHT)

    val invalid =
      parse("\u001B[?997;0n\u001B[?997;3n\u001B[?996;1n\u001B[997;1n\u001B[?997n")
        .buildCapabilities(AnsiLevel.ANSI16)
    assertThat(invalid.theme).isEqualTo(TerminalTheme.UNKNOWN)

    val validThenInvalid = parse("\u001B[?997;1n\u001B[?997;9n").buildCapabilities(AnsiLevel.ANSI16)
    assertThat(validThenInvalid.theme).isEqualTo(TerminalTheme.DARK)
  }

  @Test
  fun feed_kittyGraphicsApc_acceptsExactOkWithStOrBelAndRejectsNonMatching() {
    val validReplies =
      listOf("\u001B_Gi=31;OK\u001B\\", "\u001B_Gi=31,p=0;OK\u001B\\", "\u001B_GI=0,i=31;OK\u0007")
    for (reply in validReplies) {
      assertThat(parse(reply).buildCapabilities(AnsiLevel.TRUECOLOR).kittyGraphics).isTrue()
    }

    val rejectedReplies =
      listOf(
        "\u001B_Gi=31;EINVAL:bad\u001B\\",
        "\u001B_Gi=31;ENOENT:missing\u001B\\",
        "\u001B_Gi=31;OKAY\u001B\\",
        "\u001B_Gi=99;OK\u001B\\",
        "\u001B_Gi=310;OK\u001B\\",
        "\u001B_Gi=31,i=99;OK\u001B\\",
        "\u001B_Gi=31\u001B\\",
        "\u001B_Xi=31;OK\u001B\\",
        "\u001B_G,i=31;OK\u001B\\",
        "\u001B_Gi=31,s=1,v=1,a=q,t=d,f=24;AAAA\u001B\\",
        "\u001B_Gi=31;OK",
      )
    for (reply in rejectedReplies) {
      assertThat(parse(reply).buildCapabilities(AnsiLevel.TRUECOLOR).kittyGraphics).isFalse()
    }
  }

  @Test
  fun feed_kittyKeyboardQuery_acceptsZeroAndFlagsAndRejectsMalformed() {
    assertThat(parse("\u001B[?0u").buildCapabilities(AnsiLevel.ANSI16).kittyKeyboard).isTrue()
    assertThat(parse("\u001B[?31u").buildCapabilities(AnsiLevel.ANSI16).kittyKeyboard).isTrue()

    val rejected =
      listOf(
        "\u001B[?u",
        "\u001B[0u",
        "\u001B[97u",
        "\u001B[?1;2u",
        "\u001B[?999999999999u",
        "\u001B[?0\$u",
      )
    for (seq in rejected) {
      assertThat(parse(seq).buildCapabilities(AnsiLevel.ANSI16).kittyKeyboard).isFalse()
    }
  }

  @Test
  fun feed_osc66Cprs_detectsWidthScaleBottomRowScrollAndRejectsInvalidCountsOrDeltas() {
    // Bottom-row scroll: s=2 scrolls screen up so r3 = r2 - 1 while col advances by 2.
    val bothScrolled =
      parse("\u001B[24;1R\u001B[24;3R\u001B[24;1R\u001B[23;3R", expectOsc66 = true)
        .buildCapabilities(AnsiLevel.TRUECOLOR)
    assertThat(bothScrolled.kittyTextSizingWidth).isTrue()
    assertThat(bothScrolled.kittyTextSizingScale).isTrue()

    val widthOnly =
      parse("\u001B[1;1R\u001B[1;3R\u001B[1;1R\u001B[1;2R", expectOsc66 = true)
        .buildCapabilities(AnsiLevel.TRUECOLOR)
    assertThat(widthOnly.kittyTextSizingWidth).isTrue()
    assertThat(widthOnly.kittyTextSizingScale).isFalse()

    val badDeltas =
      parse("\u001B[1;1R\u001B[1;1R\u001B[1;1R\u001B[1;4R", expectOsc66 = true)
        .buildCapabilities(AnsiLevel.TRUECOLOR)
    assertThat(badDeltas.kittyTextSizingWidth).isFalse()
    assertThat(badDeltas.kittyTextSizingScale).isFalse()

    val truncated =
      parse("\u001B[1;1R\u001B[1;3R", expectOsc66 = true).buildCapabilities(AnsiLevel.TRUECOLOR)
    assertThat(truncated.kittyTextSizingWidth).isFalse()
    assertThat(truncated.kittyTextSizingScale).isFalse()

    val extraCpr =
      parse("\u001B[1;1R\u001B[1;3R\u001B[1;1R\u001B[1;3R\u001B[1;5R", expectOsc66 = true)
        .buildCapabilities(AnsiLevel.TRUECOLOR)
    assertThat(extraCpr.kittyTextSizingWidth).isFalse()
    assertThat(extraCpr.kittyTextSizingScale).isFalse()

    val disabled =
      parse("\u001B[1;1R\u001B[1;3R\u001B[1;1R\u001B[1;3R", expectOsc66 = false)
        .buildCapabilities(AnsiLevel.TRUECOLOR)
    assertThat(disabled.kittyTextSizingWidth).isFalse()
    assertThat(disabled.kittyTextSizingScale).isFalse()
  }

  @Test
  fun feed_utf8HighBytesAndMidSequenceAborts_doesNotSpoofC1AndRecoversCleanly() {
    // 0x9B (8-bit CSI) and 0x9F (8-bit APC) must NOT trigger sequences.
    val parser = ProbeResponseParser(expectOsc66Cprs = false)
    val c1Spoof =
      byteArrayOf(0x9B.toByte(), '?'.code.toByte(), '0'.code.toByte(), 'u'.code.toByte()) +
        byteArrayOf(0x9F.toByte()) +
        "Gi=31;OK".toByteArray(StandardCharsets.UTF_8) +
        byteArrayOf(0x9C.toByte()) +
        byteArrayOf(
          0x9B.toByte(),
          '?'.code.toByte(),
          '6'.code.toByte(),
          '2'.code.toByte(),
          'c'.code.toByte(),
        )
    for (b in c1Spoof) parser.feed(b.toInt() and 0xFF)
    assertThat(parser.da1Received).isFalse()
    assertThat(parser.buildCapabilities(AnsiLevel.ANSI16).kittyGraphics).isFalse()
    assertThat(parser.buildCapabilities(AnsiLevel.ANSI16).kittyKeyboard).isFalse()

    // Mid-CSI ESC, CAN/SUB aborts, skipped OSC/DCS, unterminated APC aborted by CSI, ESC ESC [.
    val recovered =
      parse(
        "\u001B[16\u001B[?2026;2\$y" +
          "\u001B[?997;1\u0018\u001B[?997;2n" +
          "\u001B]0;window title\u001B\\" +
          "\u001BP+q544e\u001B\\" +
          "\u001B_Gi=31;OK\u001B\u001B[?62;c",
      )
    assertThat(recovered.da1Received).isTrue()
    val caps = recovered.buildCapabilities(AnsiLevel.ANSI256)
    assertThat(caps.synchronizedOutput).isTrue()
    assertThat(caps.theme).isEqualTo(TerminalTheme.LIGHT)
    assertThat(caps.kittyGraphics).isFalse()
  }

  @Test
  fun feed_oversizedCsiAndApcPayloads_discardsOversizedAndParsesFollowingValid() {
    val hugeCsi = "\u001B[" + "1;".repeat(200) + "m"
    val hugeApc = "\u001B_Gi=31," + "a=1,".repeat(300) + ";OK\u001B\\"
    val parser = parse(hugeCsi + hugeApc + "\u001B[6;20;10t\u001B[?62c")

    assertThat(parser.da1Received).isTrue()
    val caps = parser.buildCapabilities(AnsiLevel.TRUECOLOR)
    assertThat(caps.kittyGraphics).isFalse()
    assertThat(caps.cellPixelWidth).isEqualTo(10)
    assertThat(caps.cellPixelHeight).isEqualTo(20)
  }

  @Test
  fun feed_abortedApcWithDoubleEsc_rejectsApcAndRecoversForSubsequentCsi() {
    val doubleEscSt = parse("\u001B_Gi=31;OK\u001B\u001B\\")
    assertThat(doubleEscSt.da1Received).isFalse()
    assertThat(doubleEscSt.buildCapabilities(AnsiLevel.TRUECOLOR).kittyGraphics).isFalse()

    val tripleEscSt = parse("\u001B_Gi=31;OK\u001B\u001B\u001B\\")
    assertThat(tripleEscSt.da1Received).isFalse()
    assertThat(tripleEscSt.buildCapabilities(AnsiLevel.TRUECOLOR).kittyGraphics).isFalse()

    val doubleEscThenDa1 = parse("\u001B_Gi=31;OK\u001B\u001B[?62;c")
    assertThat(doubleEscThenDa1.da1Received).isTrue()
    assertThat(doubleEscThenDa1.buildCapabilities(AnsiLevel.TRUECOLOR).kittyGraphics).isFalse()
  }

  @Test
  fun feed_ignoredControlStringsContainingDa1Payload_doesNotTriggerDa1() {
    val isolatedStrings =
      listOf(
        "\u001B]0;window ?62;c\u0007",
        "\u001B]0;window [?62;c\u001B\\",
        "\u001BP+q544e;?62;c\u001B\\",
        "\u001B^private ?62;c\u001B\\",
        "\u001BXsos ?62;c\u001B\\",
      )
    for (seq in isolatedStrings) {
      val parser = parse(seq)
      assertThat(parser.da1Received).isFalse()
      assertThat(parser.buildCapabilities(AnsiLevel.ANSI16))
        .isEqualTo(TerminalCapabilities(ansiLevel = AnsiLevel.ANSI16))
    }

    val sosAndPmBeforeDa1 = parse("\u001BXsos payload\u001B\\\u001B^pm payload\u001B\\\u001B[?62;c")
    assertThat(sosAndPmBeforeDa1.da1Received).isTrue()
  }

  @Test
  fun feed_subControlByteMidCsiAndMidApc_abortsAndRecoversForNextSequence() {
    val abortedDa1 = parse("\u001B[?62;\u001Ac")
    assertThat(abortedDa1.da1Received).isFalse()

    val abortedCsiThenValid = parse("\u001B[?997;1\u001A\u001B[?997;2n\u001B[?62;c")
    assertThat(abortedCsiThenValid.da1Received).isTrue()
    assertThat(abortedCsiThenValid.buildCapabilities(AnsiLevel.ANSI16).theme)
      .isEqualTo(TerminalTheme.LIGHT)

    val abortedApcOnly = parse("\u001B_Gi=31;OK\u001A\u001B\\")
    assertThat(abortedApcOnly.buildCapabilities(AnsiLevel.TRUECOLOR).kittyGraphics).isFalse()

    val abortedApcThenValid = parse("\u001B_Gi=31;OK\u001A\u001B[?2026;2\$y\u001B[?62;c")
    assertThat(abortedApcThenValid.da1Received).isTrue()
    val caps = abortedApcThenValid.buildCapabilities(AnsiLevel.TRUECOLOR)
    assertThat(caps.kittyGraphics).isFalse()
    assertThat(caps.synchronizedOutput).isTrue()
  }

  private fun parse(text: String, expectOsc66: Boolean = false): ProbeResponseParser {
    val parser = ProbeResponseParser(expectOsc66Cprs = expectOsc66)
    for (b in text.toByteArray(StandardCharsets.UTF_8)) parser.feed(b.toInt() and 0xFF)
    return parser
  }
}
