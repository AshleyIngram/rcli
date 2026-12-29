package codes.ingram.rcli.conformance.ref

import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class CmpReferencePlayerRendererTest {
  private fun loadCuratedFixtureBytes(fileName: String): ByteArray {
    val path =
      Path.of("../rcli-conformance/src/main/resources/corpus/curated/$fileName").normalize()
    return Files.readAllBytes(path)
  }

  @Test
  fun renderToPng_curatedFixtures_producesDeterministicExpectedSizeNonBlankPngs() {
    for (fileName in listOf("pie_chart.rc", "c_modifier_border.rc", "c_text.rc")) {
      val bytes = loadCuratedFixtureBytes(fileName)
      val first = CmpReferencePlayerRenderer.renderToPng(bytes, widthPx = 320, heightPx = 240)
      val second = CmpReferencePlayerRenderer.renderToPng(bytes, widthPx = 320, heightPx = 240)

      assertThat(first).isEqualTo(second)
      val img = checkNotNull(ImageIO.read(ByteArrayInputStream(first)))
      assertThat(img.width).isEqualTo(320)
      assertThat(img.height).isEqualTo(240)
      val pixels = img.getRGB(0, 0, img.width, img.height, null, 0, img.width)
      assertThat(pixels.distinct().size).isGreaterThan(1)
    }
  }

  @Test
  fun renderToPng_lightVsDarkTheme_usesExactAnsiToPngBackdropColors() {
    val bytes = loadCuratedFixtureBytes("c_text.rc")
    val darkPng = CmpReferencePlayerRenderer.renderToPng(bytes, 240, 120, darkTheme = true)
    val lightPng = CmpReferencePlayerRenderer.renderToPng(bytes, 240, 120, darkTheme = false)

    assertThat(darkPng).isNotEqualTo(lightPng)
    val darkImg = checkNotNull(ImageIO.read(ByteArrayInputStream(darkPng)))
    val lightImg = checkNotNull(ImageIO.read(ByteArrayInputStream(lightPng)))
    assertThat(darkImg.getRGB(239, 119)).isEqualTo(CmpReferencePlayerRenderer.DARK_BG_ARGB.toInt())
    assertThat(lightImg.getRGB(239, 119))
      .isEqualTo(CmpReferencePlayerRenderer.LIGHT_BG_ARGB.toInt())
  }

  @Test
  fun main_singleCommandWithElapsedSeconds_writesExpectedPng(@TempDir tmp: Path) {
    val inRc = tmp.resolve("c_text.rc")
    Files.write(inRc, loadCuratedFixtureBytes("c_text.rc"))
    val outPng = tmp.resolve("nested/c_text.png")

    main(
      arrayOf(
        "single",
        inRc.toString(),
        outPng.toString(),
        "240",
        "120",
        "dark",
        CmpReferencePlayerRenderer.DEFAULT_EPOCH_MILLIS.toString(),
        "0.25",
      ),
    )

    assertThat(Files.isRegularFile(outPng)).isTrue()
    val img = checkNotNull(ImageIO.read(outPng.toFile()))
    assertThat(img.width).isEqualTo(240)
    assertThat(img.height).isEqualTo(120)
  }

  @Test
  fun runBatch_mixedValidCorruptAndInvalidTheme_writesOkAndSanitizedErr(@TempDir tmp: Path) {
    val validRc = tmp.resolve("c_text.rc")
    Files.write(validRc, loadCuratedFixtureBytes("c_text.rc"))
    val badRc = tmp.resolve("corrupt.rc")
    Files.write(badRc, byteArrayOf(0x00, 0x01, 0x02, 0x03))

    val validPng = tmp.resolve("out/c_text.png")
    val badPng = tmp.resolve("out/corrupt.png")
    val badThemePng = tmp.resolve("out/bad_theme.png")
    val jobs = tmp.resolve("jobs.tsv")
    val results = tmp.resolve("results.tsv")
    val epoch = CmpReferencePlayerRenderer.DEFAULT_EPOCH_MILLIS
    Files.writeString(
      jobs,
      listOf(
          listOf("c_text", validRc, validPng, 240, 120, "dark", epoch, "0.0").joinToString("\t"),
          listOf("corrupt", badRc, badPng, 240, 120, "dark", epoch, "0.0").joinToString("\t"),
          listOf("bad_theme", validRc, badThemePng, 240, 120, "lgiht", epoch, "0.0")
            .joinToString("\t"),
        )
        .joinToString("\n"),
    )

    main(arrayOf("batch", jobs.toString(), results.toString()))

    val lines = Files.readAllLines(results)
    assertThat(lines).hasSize(3)
    assertThat(lines[0]).isEqualTo("c_text\tOK")
    assertThat(lines[1].split('\t')).hasSize(3)
    assertThat(lines[1]).startsWith("corrupt\tERR\t")
    assertThat(lines[2]).startsWith("bad_theme\tERR\t")
    assertThat(Files.isRegularFile(validPng)).isTrue()
    assertThat(Files.exists(badPng)).isFalse()
    assertThat(Files.exists(badThemePng)).isFalse()
  }

  @Test
  fun runBatch_emptyManifest_writesEmptyResultsFile(@TempDir tmp: Path) {
    val jobs = tmp.resolve("empty.tsv")
    val results = tmp.resolve("results.tsv")
    Files.writeString(jobs, "\n  \n")

    CmpReferencePlayerRenderer.runBatch(jobs, results)

    assertThat(Files.readString(results)).isEmpty()
  }

  @Test
  fun renderToPngAndCli_invalidArguments_throwsIllegalArgument(@TempDir tmp: Path) {
    val valid = loadCuratedFixtureBytes("c_text.rc")
    assertFailsWith<IllegalArgumentException> {
      CmpReferencePlayerRenderer.renderToPng(ByteArray(0), 100, 100)
    }
    assertFailsWith<IllegalArgumentException> {
      CmpReferencePlayerRenderer.renderToPng(valid, 0, 100)
    }
    assertFailsWith<IllegalArgumentException> {
      CmpReferencePlayerRenderer.renderToPng(
        valid,
        CmpReferencePlayerRenderer.MAX_DIMENSION_PX + 1,
        100,
      )
    }
    assertFailsWith<IllegalArgumentException> {
      CmpReferencePlayerRenderer.renderToPng(valid, 100, -1)
    }
    assertFailsWith<IllegalArgumentException> {
      CmpReferencePlayerRenderer.renderToPng(valid, 100, 100, density = Float.NaN)
    }
    assertFailsWith<IllegalArgumentException> {
      CmpReferencePlayerRenderer.renderToPng(
        valid,
        100,
        100,
        elapsedSeconds = Float.POSITIVE_INFINITY,
      )
    }
    assertFailsWith<IllegalArgumentException> {
      CmpReferencePlayerRenderer.renderToPng(
        valid,
        100,
        100,
        elapsedSeconds = CmpReferencePlayerRenderer.MAX_ELAPSED_SECONDS + 1f,
      )
    }
    assertFailsWith<Exception> {
      CmpReferencePlayerRenderer.renderToPng(byteArrayOf(0x00, 0x01, 0x02, 0x03), 100, 100)
    }

    assertFailsWith<IllegalArgumentException> { main(emptyArray()) }
    assertFailsWith<IllegalArgumentException> { main(arrayOf("unknown")) }
    assertFailsWith<IllegalArgumentException> { main(arrayOf("batch", "a", "b", "extra")) }
    assertFailsWith<IllegalArgumentException> {
      CmpReferencePlayerRenderer.runBatch(tmp.resolve("missing.tsv"), tmp.resolve("out.tsv"))
    }
    val malformed = tmp.resolve("malformed.tsv")
    Files.writeString(malformed, "only\tthree\tcolumns\n")
    assertFailsWith<IllegalArgumentException> {
      CmpReferencePlayerRenderer.runBatch(malformed, tmp.resolve("out.tsv"))
    }
  }
}
