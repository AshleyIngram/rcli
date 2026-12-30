package codes.ingram.rcli.app

import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.tty.TerminalCapabilities
import codes.ingram.rcli.tty.TerminalSize
import codes.ingram.rcli.tty.TestTerminalBackend
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.testing.test
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir

class VariableOverrideParserTest {
  @TempDir lateinit var tempDir: Path

  @Test
  fun parseVariableOverrides_inferredAndTypedValues_parsesAllSupportedTypes() {
    assertThat(parseVariableOverrides(emptyList(), emptyList())).isEmpty()

    val parsed =
      parseVariableOverrides(
        rawVars =
          listOf(
            "title=Hello=World",
            "count=42",
            "big=5000000000",
            "ratio=1.5",
            "enabled=true",
            "forcedStr=str:123",
            "forcedInt=int:-7",
            "forcedLong=long:99",
            "forcedFloat=float:2.25",
            "forcedBool=bool:FALSE",
            "dup=first",
            "dup=second",
          ),
        rawColors = listOf("accent=#12AB34", "overlay=80FF00AA"),
      )

    assertThat(parsed["title"]).isEqualTo("Hello=World")
    assertThat(parsed["count"]).isEqualTo(42)
    assertThat(parsed["big"]).isEqualTo(5000000000L)
    assertThat(parsed["ratio"]).isEqualTo(1.5f)
    assertThat(parsed["enabled"]).isEqualTo(true)
    assertThat(parsed["forcedStr"]).isEqualTo("123")
    assertThat(parsed["forcedInt"]).isEqualTo(-7)
    assertThat(parsed["forcedLong"]).isEqualTo(99L)
    assertThat(parsed["forcedFloat"]).isEqualTo(2.25f)
    assertThat(parsed["forcedBool"]).isEqualTo(false)
    assertThat(parsed["dup"]).isEqualTo("second")
    assertThat(parsed["accent"]).isEqualTo(TerminalColor.Rgb(0xFF12AB34.toInt()))
    assertThat(parsed["overlay"]).isEqualTo(TerminalColor.Rgb(0x80FF00AA.toInt()))
  }

  @Test
  fun parseVariableOverrides_malformedEntries_throwsUsageError() {
    val invalidVars =
      listOf(
        "noequals",
        "=value",
        "   =value",
        "n=int:abc",
        "n=long:abc",
        "n=float:NaN",
        "n=float:Infinity",
        "n=bool:yes",
      )
    for (bad in invalidVars) {
      assertThrows<UsageError> { parseVariableOverrides(listOf(bad), emptyList()) }
    }

    val invalidColors =
      listOf(
        "noequals",
        "   =#FF0000",
        "accent=#FFF",
        "accent=#1234567",
        "accent=#GGGGGG",
        "accent=#+12345",
        "accent=#-12345",
        "accent=+1234567",
        "accent=-1234567",
        "accent=#\uFF10\uFF11\uFF12\uFF13\uFF14\uFF15",
      )
    for (bad in invalidColors) {
      assertThrows<UsageError> { parseVariableOverrides(emptyList(), listOf(bad)) }
    }

    // Untyped non-finite float strings, unknown colon prefixes, and empty values stay Strings.
    val fallbackStrings =
      parseVariableOverrides(
        rawVars = listOf("nan=NaN", "inf=Infinity", "url=https://example.com", "empty="),
        rawColors = emptyList(),
      )
    assertThat(fallbackStrings["nan"]).isEqualTo("NaN")
    assertThat(fallbackStrings["inf"]).isEqualTo("Infinity")
    assertThat(fallbackStrings["url"]).isEqualTo("https://example.com")
    assertThat(fallbackStrings["empty"]).isEqualTo("")
  }

  @Test
  fun render_varAndColorOverrides_appliesTextAndColorToOutput() {
    val textDoc = writeFixtureFile(tempDir, "rich.rc", encodeRichSampleDocument("Default Title"))
    val baseline = createRcliCommand().test("render $textDoc --profile plain --cols 30 --rows 5")
    val overridden =
      createRcliCommand()
        .test("render $textDoc --profile plain --cols 30 --rows 5 --var title=CustomTitle")
    assertThat(baseline.statusCode).isEqualTo(0)
    assertThat(overridden.statusCode).isEqualTo(0)
    assertThat(baseline.stdout).contains("Default Title")
    assertThat(overridden.stdout).contains("CustomTitle")
    assertThat(overridden.stdout).doesNotContain("Default Title")

    val colorDoc = writeFixtureFile(tempDir, "themed.rc", encodeThemedDocument())
    val defaultColor =
      createRcliCommand()
        .test("render $colorDoc --profile standard --cols 20 --rows 4 --theme dark")
    val customColor =
      createRcliCommand()
        .test(
          listOf(
            "render",
            colorDoc.toString(),
            "--profile",
            "standard",
            "--cols",
            "20",
            "--rows",
            "4",
            "--theme",
            "dark",
            "--color",
            "accent=#FF1122",
          ),
        )
    assertThat(defaultColor.statusCode).isEqualTo(0)
    assertThat(customColor.stderr).isEmpty()
    assertThat(customColor.statusCode).isEqualTo(0)
    assertThat(defaultColor.stdout).doesNotContain("38;2;255;17;34")
    assertThat(customColor.stdout).contains("38;2;255;17;34")
  }

  @Test
  fun play_varAndColorOverrides_appliesInPipeAndTerminalModes() {
    val textDoc = writeFixtureFile(tempDir, "play.rc", encodeRichSampleDocument("Original"))
    val pipeOut = ByteArrayOutputStream()
    val pipeResult =
      PlayCommand(pipeOutput = { pipeOut })
        .test("--pipe --cols 30 --rows 5 --var title=PipedOverride $textDoc")
    assertThat(pipeResult.statusCode).isEqualTo(0)
    val pipeText = pipeOut.toString(Charsets.UTF_8)
    assertThat(pipeText).contains("PipedOverride")
    assertThat(pipeText).doesNotContain("Original")

    val colorDoc = writeFixtureFile(tempDir, "play-themed.rc", encodeThemedDocument())
    val colorPipeOut = ByteArrayOutputStream()
    val colorPipeResult =
      PlayCommand(pipeOutput = { colorPipeOut })
        .test(
          listOf(
            "--pipe",
            "--cols",
            "20",
            "--rows",
            "4",
            "--theme",
            "dark",
            "--color",
            "accent=#11EE22",
            colorDoc.toString(),
          ),
        )
    assertThat(colorPipeResult.statusCode).isEqualTo(0)
    assertThat(colorPipeOut.toString(Charsets.UTF_8)).contains("38;2;17;238;34")

    val sentQuit = AtomicBoolean(false)
    val backend = TestTerminalBackend(initialSize = TerminalSize(40, 10))
    backend.onWrite = {
      if (!sentQuit.get() && backend.writtenText().contains("LiveOverride")) {
        if (sentQuit.compareAndSet(false, true)) {
          backend.pushInput(byteArrayOf(0x11)) // Ctrl+Q
        }
      }
    }
    val caps = TerminalCapabilities(ansiLevel = AnsiLevel.TRUECOLOR, kittyGraphics = false)
    val termResult =
      PlayCommand(backendProvider = { backend }, capabilitiesOverride = caps)
        .test("$textDoc --profile standard --var title=LiveOverride")
    assertThat(termResult.statusCode).isEqualTo(0)
    assertThat(backend.writtenText()).contains("LiveOverride")
    assertThat(backend.writtenText()).doesNotContain("Original")

    // Negative control: malformed --color returns non-zero without drawing to pipe.
    val badPipe = ByteArrayOutputStream()
    val badResult =
      PlayCommand(pipeOutput = { badPipe }).test("--pipe --color accent=nothex $textDoc")
    assertThat(badResult.statusCode).isNotEqualTo(0)
    assertThat(badPipe.size()).isEqualTo(0)
  }
}
