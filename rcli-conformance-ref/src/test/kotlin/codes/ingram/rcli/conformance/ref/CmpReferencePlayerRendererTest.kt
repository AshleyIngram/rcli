package codes.ingram.rcli.conformance.ref

import com.google.common.truth.Truth.assertThat
import ee.schimke.composeai.rcplayer.compose.RcTypefaceLoader
import ee.schimke.composeai.rcplayer.runtime.RcTimeSnapshot
import ee.schimke.composeai.rcplayer.runtime.RcTimeSource
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.TimeZone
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

  private fun encodeSrcOutEraseDocument(width: Int = 120, height: Int = 80): ByteArray {
    val baos = ByteArrayOutputStream()
    DataOutputStream(baos).use { out ->
      // Header v1.0.0: opcode 0, major=1, minor=0, patch=0, width, height, capabilities=0
      out.writeByte(0)
      out.writeInt(1)
      out.writeInt(0)
      out.writeInt(0)
      out.writeInt(width)
      out.writeInt(height)
      out.writeLong(0L)
      // PaintData: opaque green (COLOR=4)
      out.writeByte(40)
      out.writeInt(2)
      out.writeInt(4)
      out.writeInt(0xFF00FF00.toInt())
      // DrawRect(0, 0, 100, 60)
      out.writeByte(42)
      out.writeFloat(0f)
      out.writeFloat(0f)
      out.writeFloat(100f)
      out.writeFloat(60f)
      // PaintData: transparent Color(0x00000000) + BlendMode(SRC_OUT=7, op=18)
      out.writeByte(40)
      out.writeInt(3)
      out.writeInt(4)
      out.writeInt(0x00000000)
      out.writeInt(18 or (7 shl 16))
      // DrawRect(0, 0, 50, 60) erases the left half of the green rect to transparent
      out.writeByte(42)
      out.writeFloat(0f)
      out.writeFloat(0f)
      out.writeFloat(50f)
      out.writeFloat(60f)
    }
    return baos.toByteArray()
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
  fun renderToPng_bundledMonoVsDefaultTypefaces_overridesTextRendering() {
    val bytes = loadCuratedFixtureBytes("c_text.rc")
    val bundled = CmpReferencePlayerRenderer.renderToPng(bytes, widthPx = 240, heightPx = 120)
    val bundledRepeat =
      CmpReferencePlayerRenderer.renderToPng(
        bytes,
        widthPx = 240,
        heightPx = 120,
        options =
          CmpReferencePlayerRenderer.RenderOptions(
            typefaces = CmpReferencePlayerRenderer.bundledMonoTypefaces,
          ),
      )
    val systemDefault =
      CmpReferencePlayerRenderer.renderToPng(
        bytes,
        widthPx = 240,
        heightPx = 120,
        options = CmpReferencePlayerRenderer.RenderOptions(typefaces = RcTypefaceLoader.Default),
      )

    assertThat(bundled).isEqualTo(bundledRepeat)
    assertThat(bundled).isNotEqualTo(systemDefault)
  }

  @Test
  fun utcTimeSource_nonUtcHostTimeZones_returnsIdenticalUtcSnapshot() {
    // 2023-11-14T22:13:20Z (Tuesday, ISO day 2, day-of-year 318).
    val epochMillis = CmpReferencePlayerRenderer.DEFAULT_EPOCH_MILLIS
    val timeSource = CmpReferencePlayerRenderer.utcTimeSource(epochMillis)
    val previousTz = TimeZone.getDefault()
    try {
      TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
      val pacificSnapshot = timeSource.snapshot(epochMillis)
      val systemPacific = RcTimeSource.System.snapshot(epochMillis)

      TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
      val tokyoSnapshot = timeSource.snapshot(epochMillis)
      val systemTokyo = RcTimeSource.System.snapshot(epochMillis)

      val expected =
        RcTimeSnapshot(
          epochMillis = epochMillis,
          year = 2023,
          month = 11,
          dayOfMonth = 14,
          dayOfYear = 318,
          hour = 22,
          minute = 13,
          second = 20,
          isoDayOfWeek = 2,
          offsetSeconds = 0,
        )
      assertThat(timeSource.currentTimeMillis()).isEqualTo(epochMillis)
      assertThat(pacificSnapshot).isEqualTo(expected)
      assertThat(tokyoSnapshot).isEqualTo(expected)

      // Distinct negative (pre-1970) timestamp: 1969-12-31T00:00:00Z (Wednesday, ISO day 3).
      val preEpochMillis = -86_400_000L
      assertThat(timeSource.snapshot(preEpochMillis))
        .isEqualTo(
          RcTimeSnapshot(
            epochMillis = preEpochMillis,
            year = 1969,
            month = 12,
            dayOfMonth = 31,
            dayOfYear = 365,
            hour = 0,
            minute = 0,
            second = 0,
            isoDayOfWeek = 3,
            offsetSeconds = 0,
          ),
        )

      // Negative control: RcTimeSource.System shifts hour/offset with host default timezone.
      assertThat(systemPacific.offsetSeconds).isNotEqualTo(systemTokyo.offsetSeconds)
      assertThat(systemPacific.hour).isNotEqualTo(systemTokyo.hour)
    } finally {
      TimeZone.setDefault(previousTz)
    }
  }

  @Test
  fun renderToPng_srcOutTransparentErase_preservesOpaqueBackdropAndRendersOpaqueContent() {
    val bytes = encodeSrcOutEraseDocument()
    val darkPng = CmpReferencePlayerRenderer.renderToPng(bytes, 120, 80, darkTheme = true)
    val lightPng = CmpReferencePlayerRenderer.renderToPng(bytes, 120, 80, darkTheme = false)

    val darkImg = checkNotNull(ImageIO.read(ByteArrayInputStream(darkPng)))
    val lightImg = checkNotNull(ImageIO.read(ByteArrayInputStream(lightPng)))
    // Left half erased by SRC_OUT must show the opaque backdrop (not transparent 0x00000000).
    assertThat(darkImg.getRGB(25, 30)).isEqualTo(CmpReferencePlayerRenderer.DARK_BG_ARGB.toInt())
    assertThat(lightImg.getRGB(25, 30)).isEqualTo(CmpReferencePlayerRenderer.LIGHT_BG_ARGB.toInt())
    // Negative control: right half remains opaque green over both backdrops.
    assertThat(darkImg.getRGB(75, 30)).isEqualTo(0xFF00FF00.toInt())
    assertThat(lightImg.getRGB(75, 30)).isEqualTo(0xFF00FF00.toInt())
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
