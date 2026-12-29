package codes.ingram.rcli.app

import com.github.ajalt.clikt.testing.test
import com.google.common.truth.Truth.assertThat
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class InspectCommandTest {
  @TempDir lateinit var tempDir: Path

  @Test
  fun rootCommand_helpFlag_listsInspectAndRenderSubcommands() {
    val result = createRcliCommand().test("--help")

    assertThat(result.statusCode).isEqualTo(0)
    assertThat(result.stdout).contains("inspect")
    assertThat(result.stdout).contains("render")
  }

  @Test
  fun inspect_defaultFlags_printsMetadataAndOmitsOptionalSections() {
    val docFile = writeFixtureFile(tempDir, "sample.rc", encodeRichSampleDocument())

    val result = createRcliCommand().test("inspect $docFile")

    assertThat(result.statusCode).isEqualTo(0)
    assertThat(result.stdout).contains("Profile: standard")
    assertThat(result.stdout).contains("Dimensions: 160x80")
    assertThat(result.stdout).contains("Content Description: Sample CLI document")
    assertThat(result.stdout).contains("Compatibility:")
    assertThat(result.stdout).doesNotContain("Opcodes:")
    assertThat(result.stdout).doesNotContain("Named Variables:")
    assertThat(result.stdout).doesNotContain("Layout Tree:")
  }

  @Test
  fun inspect_opsVarsLayoutFlags_printsHistogramVariablesAndMeasuredLayoutTree() {
    val docFile = writeFixtureFile(tempDir, "sample.rc", encodeRichSampleDocument())

    val result = createRcliCommand().test("inspect $docFile --ops --vars --layout")

    assertThat(result.statusCode).isEqualTo(0)
    assertThat(result.stdout).contains("Opcodes:")
    assertThat(result.stdout).contains("DRAW_CIRCLE")
    assertThat(result.stdout).contains("APPROXIMATED")
    assertThat(result.stdout).contains("Named Variables:")
    assertThat(result.stdout).contains("name=title")
    assertThat(result.stdout).contains("name=count")
    assertThat(result.stdout).contains("Layout Tree:")
    assertThat(result.stdout).contains("LAYOUT id=1 type=RootLayoutComponent")
    assertThat(result.stdout).contains("LAYOUT id=2 type=BoxLayout")
  }

  @Test
  fun inspect_kittyProfile_upgradesVectorOpcodeToSupported() {
    val docFile = writeFixtureFile(tempDir, "sample.rc", encodeRichSampleDocument())

    val standardResult =
      createRcliCommand().test("inspect $docFile --profile standard --json --ops")
    val kittyResult = createRcliCommand().test("inspect $docFile --profile kitty --json --ops")

    assertThat(standardResult.statusCode).isEqualTo(0)
    assertThat(kittyResult.statusCode).isEqualTo(0)

    val standardJson = Json.parseToJsonElement(standardResult.stdout).jsonObject
    val kittyJson = Json.parseToJsonElement(kittyResult.stdout).jsonObject

    assertThat(standardJson["profile"]!!.jsonPrimitive.content).isEqualTo("standard")
    assertThat(kittyJson["profile"]!!.jsonPrimitive.content).isEqualTo("kitty")

    val standardCompat = standardJson["compatibility"]!!.jsonObject
    val kittyCompat = kittyJson["compatibility"]!!.jsonObject
    assertThat(standardCompat["approximatedOpcodeCount"]!!.jsonPrimitive.int).isGreaterThan(0)
    assertThat(kittyCompat["approximatedOpcodeCount"]!!.jsonPrimitive.int).isEqualTo(0)
    assertThat(kittyCompat["isFullySupported"]!!.jsonPrimitive.boolean).isTrue()
  }

  @Test
  fun inspect_jsonFlag_emitsValidJsonAndRespectsOptionalSections() {
    val docFile = writeFixtureFile(tempDir, "sample.rc", encodeRichSampleDocument())

    val minimalResult = createRcliCommand().test("inspect $docFile --json")
    assertThat(minimalResult.statusCode).isEqualTo(0)
    val minimalJson = Json.parseToJsonElement(minimalResult.stdout).jsonObject
    assertThat(minimalJson["width"]!!.jsonPrimitive.int).isEqualTo(160)
    assertThat(minimalJson["height"]!!.jsonPrimitive.int).isEqualTo(80)
    assertThat(minimalJson["contentDescription"]!!.jsonPrimitive.content)
      .isEqualTo("Sample CLI document")
    assertThat(minimalJson.containsKey("opcodes")).isFalse()
    assertThat(minimalJson.containsKey("variables")).isFalse()
    assertThat(minimalJson.containsKey("layoutTree")).isFalse()

    val fullResult = createRcliCommand().test("inspect $docFile --json --ops --vars --layout")
    assertThat(fullResult.statusCode).isEqualTo(0)
    val fullJson = Json.parseToJsonElement(fullResult.stdout).jsonObject
    assertThat(fullJson["opcodes"]!!.jsonArray).isNotEmpty()
    assertThat(fullJson["variables"]!!.jsonArray).hasSize(2)
    assertThat(fullJson["layoutTree"]!!.jsonPrimitive.content)
      .contains("LAYOUT id=1 type=RootLayoutComponent")
  }

  @Test
  fun inspect_missingFile_exitsNonZeroWithError() {
    val missing = tempDir.resolve("does-not-exist.rc")

    val result = createRcliCommand().test("inspect $missing")

    assertThat(result.statusCode).isNotEqualTo(0)
    assertThat(result.stderr).isNotEmpty()
  }

  @Test
  fun inspect_invalidRcBytes_exitsWithStatusOneAndError() {
    val invalidFile = writeFixtureFile(tempDir, "corrupt.rc", byteArrayOf(0x01, 0x02, 0x03, 0x04))

    val result = createRcliCommand().test("inspect $invalidFile")

    assertThat(result.statusCode).isEqualTo(1)
    assertThat(result.stderr).contains("Invalid RemoteCompose document")
  }

  @Test
  fun inspect_invalidProfileFlag_exitsNonZero() {
    val docFile = writeFixtureFile(tempDir, "sample.rc", encodeRichSampleDocument())

    val result = createRcliCommand().test("inspect $docFile --profile unknown")

    assertThat(result.statusCode).isNotEqualTo(0)
    assertThat(result.stderr).contains("unknown")
  }
}
