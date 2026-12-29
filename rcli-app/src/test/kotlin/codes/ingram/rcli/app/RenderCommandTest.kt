package codes.ingram.rcli.app

import com.github.ajalt.clikt.testing.test
import com.google.common.truth.Truth.assertThat
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class RenderCommandTest {
  @TempDir lateinit var tempDir: Path

  @Test
  fun render_plainProfile_emitsPureTextMatchingDimensionsWithoutEscapes() {
    val docFile = writeFixtureFile(tempDir, "sample.rc", encodeRichSampleDocument("Hello Plain"))

    val result = createRcliCommand().test("render $docFile --profile plain --cols 30 --rows 6")

    assertThat(result.statusCode).isEqualTo(0)
    assertThat(result.stdout).doesNotContain("\u001b")
    assertThat(result.stdout).contains("Hello Plain")
    val lines = result.stdout.trimEnd('\n').split('\n')
    assertThat(lines).hasSize(6)
    assertThat(lines.first().length).isEqualTo(30)
  }

  @Test
  fun render_standardVsKittyProfile_emitsDistinctWireProtocols() {
    val docFile = writeFixtureFile(tempDir, "sample.rc", encodeRichSampleDocument("Hello Hybrid"))

    val standardResult =
      createRcliCommand().test("render $docFile --profile standard --cols 40 --rows 10")
    val kittyResult =
      createRcliCommand().test("render $docFile --profile kitty --cols 40 --rows 10")

    assertThat(standardResult.statusCode).isEqualTo(0)
    assertThat(kittyResult.statusCode).isEqualTo(0)

    assertThat(standardResult.stdout).contains("\u001b[")
    assertThat(standardResult.stdout).contains("Hello Hybrid")
    assertThat(standardResult.stdout).doesNotContain("\u001b_G")

    assertThat(kittyResult.stdout).contains("\u001b[?2026h")
    assertThat(kittyResult.stdout).contains("\u001b_G")
    assertThat(kittyResult.stdout).contains("Hello Hybrid")
  }

  @Test
  fun render_outFlag_writesRenderedOutputToFileAndKeepsStdoutEmpty() {
    val docFile = writeFixtureFile(tempDir, "sample.rc", encodeRichSampleDocument("File Output"))
    val outFile = tempDir.resolve("nested/out.txt")

    val result =
      createRcliCommand().test("render $docFile --profile plain --cols 24 --rows 4 --out $outFile")

    assertThat(result.statusCode).isEqualTo(0)
    assertThat(result.stdout).isEmpty()
    assertThat(Files.exists(outFile)).isTrue()
    val content = Files.readString(outFile, StandardCharsets.UTF_8)
    assertThat(content).contains("File Output")
    assertThat(content).doesNotContain("\u001b")
  }

  @Test
  fun render_lightVsDarkTheme_switchesRenderedThemeContent() {
    val docFile = writeFixtureFile(tempDir, "themed.rc", encodeThemedDocument())

    val darkResult =
      createRcliCommand().test("render $docFile --profile plain --cols 20 --rows 4 --theme dark")
    val lightResult =
      createRcliCommand().test("render $docFile --profile plain --cols 20 --rows 4 --theme light")

    assertThat(darkResult.statusCode).isEqualTo(0)
    assertThat(lightResult.statusCode).isEqualTo(0)
    assertThat(darkResult.stdout).contains("DARK")
    assertThat(darkResult.stdout).doesNotContain("LIGHT")
    assertThat(lightResult.stdout).contains("LIGHT")
    assertThat(lightResult.stdout).doesNotContain("DARK")
  }

  @Test
  fun render_timeMsFlag_isDeterministicAndAdvancesAnimationClock() {
    val docFile = writeFixtureFile(tempDir, "timed.rc", encodeTimedTextDocument())

    val t0First =
      createRcliCommand().test("render $docFile --profile plain --cols 20 --rows 3 --time-ms 0")
    val t0Second =
      createRcliCommand().test("render $docFile --profile plain --cols 20 --rows 3 --time-ms 0")
    val t2500 =
      createRcliCommand().test("render $docFile --profile plain --cols 20 --rows 3 --time-ms 2500")

    assertThat(t0First.statusCode).isEqualTo(0)
    assertThat(t0Second.statusCode).isEqualTo(0)
    assertThat(t2500.statusCode).isEqualTo(0)
    assertThat(t0First.stdout).isEqualTo(t0Second.stdout)
    assertThat(t0First.stdout).contains("0.0")
    assertThat(t2500.stdout).contains("2.5")
    assertThat(t2500.stdout).isNotEqualTo(t0First.stdout)
  }

  @Test
  fun render_missingFile_exitsNonZeroWithError() {
    val missing = tempDir.resolve("missing.rc")

    val result = createRcliCommand().test("render $missing")

    assertThat(result.statusCode).isNotEqualTo(0)
    assertThat(result.stderr).isNotEmpty()
  }

  @Test
  fun render_invalidRcBytes_exitsWithStatusOneAndError() {
    val invalidFile = writeFixtureFile(tempDir, "bad.rc", byteArrayOf(0x00, 0x01, 0x02))

    val result = createRcliCommand().test("render $invalidFile --profile plain")

    assertThat(result.statusCode).isEqualTo(1)
    assertThat(result.stderr).contains("Failed to render")
  }

  @Test
  fun render_invalidFlags_exitsNonZero() {
    val docFile = writeFixtureFile(tempDir, "sample.rc", encodeRichSampleDocument())

    val badCols = createRcliCommand().test("render $docFile --cols 0")
    val badRows = createRcliCommand().test("render $docFile --rows -2")
    val badTime = createRcliCommand().test("render $docFile --time-ms -1")
    val badProfile = createRcliCommand().test("render $docFile --profile bogus")
    val badTheme = createRcliCommand().test("render $docFile --theme neon")

    assertThat(badCols.statusCode).isNotEqualTo(0)
    assertThat(badRows.statusCode).isNotEqualTo(0)
    assertThat(badTime.statusCode).isNotEqualTo(0)
    assertThat(badProfile.statusCode).isNotEqualTo(0)
    assertThat(badTheme.statusCode).isNotEqualTo(0)
  }
}
