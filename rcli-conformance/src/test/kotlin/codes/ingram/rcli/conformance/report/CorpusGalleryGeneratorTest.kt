package codes.ingram.rcli.conformance.report

import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.RcProfiles
import androidx.compose.remote.core.WireBuffer
import androidx.compose.remote.core.operations.ColorTheme
import androidx.compose.remote.core.operations.DrawRect
import androidx.compose.remote.core.operations.Header
import androidx.compose.remote.core.operations.PaintData
import androidx.compose.remote.core.operations.TextData
import androidx.compose.remote.core.operations.paint.PaintBundle
import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.conformance.corpus.CuratedCorpusLoader
import codes.ingram.rcli.conformance.corpus.CuratedCorpusManifest
import codes.ingram.rcli.conformance.corpus.CuratedFixture
import codes.ingram.rcli.conformance.corpus.CuratedFixtureEntry
import codes.ingram.rcli.conformance.corpus.UpstreamCorpusSource
import codes.ingram.rcli.conformance.screenshot.AnsiToPngRenderer
import codes.ingram.rcli.conformance.tier1.FakeRemoteClock
import codes.ingram.rcli.core.context.SystemColorPalette
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.assertFailsWith
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class CorpusGalleryGeneratorTest {
  @Test
  fun generate_curatedFixtures_writesIndexHtmlAndSideBySidePngsWithHighSsim(@TempDir tmp: Path) {
    val fixtures =
      listOf(
        CuratedCorpusLoader.loadById("c_text"),
        CuratedCorpusLoader.loadById("c_modifier_border"),
      )
    val config = CorpusGalleryConfig(metrics = TerminalMetrics(columns = 32, rows = 12))

    val result =
      CorpusGalleryGenerator.generate(
        fixtures,
        tmp,
        corpusLabel = "curated",
        config = config,
        referenceRenderer = null,
      )

    assertThat(result.totalCount).isEqualTo(2)
    assertThat(result.passedCount).isEqualTo(2)
    assertThat(result.failedCount).isEqualTo(0)
    assertThat(result.minSsim).isAtLeast(0.99)

    val indexHtml = Files.readString(tmp.resolve("index.html"))
    assertThat(indexHtml).contains("Corpus: <code>curated</code>")
    assertThat(indexHtml).doesNotContain("Reference (CMP)")
    assertThat(indexHtml).doesNotContain("Sort: Lowest Ref SSIM")
    for (entry in result.entries) {
      assertThat(entry.passed(config.minSsim)).isTrue()
      assertThat(entry.errorMessage).isNull()
      assertThat(entry.malformedSequences).isEmpty()
      val stdPath = tmp.resolve("images").resolve(checkNotNull(entry.images.standardPng))
      val refPath = tmp.resolve("images").resolve(checkNotNull(entry.images.kittyReferencePng))
      val wirePath = tmp.resolve("images").resolve(checkNotNull(entry.images.kittyCompositedPng))
      val diffPath = tmp.resolve("images").resolve(checkNotNull(entry.images.diffPng))
      assertThat(Files.isRegularFile(stdPath)).isTrue()
      assertThat(Files.isRegularFile(refPath)).isTrue()
      assertThat(Files.isRegularFile(wirePath)).isTrue()
      assertThat(Files.isRegularFile(diffPath)).isTrue()

      val refImg = checkNotNull(ImageIO.read(refPath.toFile()))
      val diffImg = checkNotNull(ImageIO.read(diffPath.toFile()))
      assertThat(diffImg.width).isEqualTo(refImg.width * 3)
      assertThat(diffImg.height).isEqualTo(refImg.height)

      assertThat(indexHtml).contains("images/${entry.images.standardPng}")
      assertThat(indexHtml).contains("images/${entry.images.kittyCompositedPng}")
      assertThat(indexHtml).contains("images/${entry.images.diffPng}")
    }
  }

  @Test
  fun generate_corruptFixtureBytes_recordsErrorWithoutAbortingRemainingFixtures(
    @TempDir tmp: Path,
  ) {
    val badBytes = byteArrayOf(0x00, 0x01, 0x02, 0x03)
    val badFixture =
      CuratedFixture(
        entry =
          CuratedFixtureEntry(
            id = "broken_fixture",
            fileName = "broken_fixture.rc",
            category = "corrupt",
            sizeBytes = badBytes.size,
            sha256 = CuratedCorpusLoader.sha256Hex(badBytes),
          ),
        bytes = badBytes,
      )
    val goodFixture = CuratedCorpusLoader.loadById("c_text")
    val config = CorpusGalleryConfig(metrics = TerminalMetrics(columns = 32, rows = 10))

    val result =
      CorpusGalleryGenerator.generate(
        listOf(badFixture, goodFixture),
        tmp,
        "mixed",
        config,
        referenceRenderer = null,
      )

    assertThat(result.totalCount).isEqualTo(2)
    assertThat(result.passedCount).isEqualTo(1)
    assertThat(result.failedCount).isEqualTo(1)

    val failed = result.entries.first { it.id == "broken_fixture" }
    val succeeded = result.entries.first { it.id == "c_text" }
    assertThat(failed.passed(config.minSsim)).isFalse()
    assertThat(failed.errorMessage).isNotNull()
    assertThat(succeeded.passed(config.minSsim)).isTrue()

    val html = Files.readString(tmp.resolve("index.html"))
    assertThat(html).contains("data-status=\"fail\"")
    assertThat(html).contains("data-status=\"pass\"")
  }

  @Test
  fun generate_withCmpReferenceRenderer_writesReferencePngAndReferenceDiff(@TempDir tmp: Path) {
    val renderer =
      checkNotNull(SubprocessCmpReferenceRenderer.fromSystemPropertyOrNull()) {
        "Expected -Drcli.cmpRefClasspath to be wired by Gradle"
      }
    val fixtures = listOf(CuratedCorpusLoader.loadById("c_text"))
    val config =
      CorpusGalleryConfig(
        metrics =
          TerminalMetrics(
            columns = 32,
            rows = 12,
            cellPixelWidth = 10f,
            cellPixelHeight = 20f,
            density = 1f,
          ),
      )

    val result =
      CorpusGalleryGenerator.generate(
        fixtures = fixtures,
        outputDir = tmp,
        corpusLabel = "curated",
        config = config,
        referenceRenderer = renderer,
      )

    assertThat(result.hasReferenceImages).isTrue()
    assertThat(result.minReferenceSsim).isNotNull()
    val entry = result.entries.single()
    val refPath = tmp.resolve("images").resolve(checkNotNull(entry.images.referencePng))
    val refDiffPath = tmp.resolve("images").resolve(checkNotNull(entry.images.referenceDiffPng))
    assertThat(Files.isRegularFile(refPath)).isTrue()
    assertThat(Files.isRegularFile(refDiffPath)).isTrue()
    assertThat(entry.referenceParity).isNotNull()

    val html = Files.readString(tmp.resolve("index.html"))
    assertThat(html).contains("Reference (CMP)")
    assertThat(html).contains("Sort: Lowest Ref SSIM")
    assertThat(html).contains("images/${entry.images.referencePng}")
    assertThat(html).contains("images/${entry.images.referenceDiffPng}")
  }

  @Test
  fun generate_referenceRendererFailure_preservesRcliPassAndSurfacesReferenceError(
    @TempDir tmp: Path,
  ) {
    val failingRef = ReferenceBatchRenderer { jobs ->
      jobs.associate { it.id to ReferenceRenderOutcome.Failure("unsupported op") }
    }
    val fixtures = listOf(CuratedCorpusLoader.loadById("c_text"))
    val config = CorpusGalleryConfig(metrics = TerminalMetrics(columns = 24, rows = 8))

    val result =
      CorpusGalleryGenerator.generate(
        fixtures = fixtures,
        outputDir = tmp,
        corpusLabel = "curated",
        config = config,
        referenceRenderer = failingRef,
      )

    val entry = result.entries.single()
    assertThat(entry.passed(config.minSsim)).isTrue()
    assertThat(entry.referenceError).isEqualTo("unsupported op")
    assertThat(result.hasReferenceImages).isFalse()

    val html = Files.readString(tmp.resolve("index.html"))
    assertThat(html).contains("Reference (CMP): unsupported op")
    assertThat(html).doesNotContain("Sort: Lowest Ref SSIM")
  }

  @Test
  fun renderHtml_xssInMetadata_escapesAllDynamicFields(@TempDir tmp: Path) {
    val entry =
      CorpusGalleryEntry(
        id = "<script>alert(1)</script>",
        fileName = "evil\".rc",
        category = "<b>cat</b>",
        sizeBytes = 42,
        images =
          CorpusGalleryImages(
            standardPng = null,
            kittyReferencePng = null,
            kittyCompositedPng = null,
            diffPng = null,
            referencePng = "ref\"<x>.png",
            referenceDiffPng = "diff\"<y>.png",
          ),
        parityMetrics =
          CorpusGalleryParity(
            wire = null,
            reference = null,
            referenceError = "<script>refBoom()</script>",
          ),
        malformedSequences = listOf("<img src=x onerror=alert(1)>"),
        errorMessage = "<script>boom()</script>",
      )
    val result =
      CorpusGalleryResult(
        outputDir = tmp,
        corpusLabel = "<script>label</script>",
        config = CorpusGalleryConfig(),
        entries = listOf(entry),
      )

    val html = CorpusGalleryGenerator.renderHtml(result)

    assertThat(html).doesNotContain("<script>alert(1)</script>")
    assertThat(html).doesNotContain("<script>boom()</script>")
    assertThat(html).doesNotContain("<script>refBoom()</script>")
    assertThat(html).doesNotContain("<script>label</script>")
    assertThat(html).doesNotContain("<img src=x onerror=alert(1)>")
    assertThat(html).doesNotContain("<b>cat</b>")
    assertThat(html).doesNotContain("evil\".rc")
    assertThat(html).doesNotContain("ref\"<x>.png")
    assertThat(html).doesNotContain("diff\"<y>.png")
    assertThat(html).contains("&lt;script&gt;alert(1)&lt;/script&gt;")
    assertThat(html).contains("&lt;script&gt;refBoom()&lt;/script&gt;")
    assertThat(html).contains("&lt;script&gt;label&lt;/script&gt;")
    assertThat(html).contains("&lt;b&gt;cat&lt;/b&gt;")
    assertThat(html).contains("evil&quot;.rc")
    assertThat(html).contains("ref&quot;&lt;x&gt;.png")
    assertThat(html).contains("diff&quot;&lt;y&gt;.png")
  }

  @Test
  fun generate_existingStaleImagesInOutputDir_removesOrphanedPngs(@TempDir tmp: Path) {
    val stalePng = tmp.resolve("images/stale-fixture-standard.png")
    Files.createDirectories(stalePng.parent)
    Files.write(stalePng, byteArrayOf(1, 2, 3))
    val config = CorpusGalleryConfig(metrics = TerminalMetrics(columns = 24, rows = 8))

    CorpusGalleryGenerator.generate(
      listOf(CuratedCorpusLoader.loadById("c_text")),
      tmp,
      "curated",
      config,
      referenceRenderer = null,
    )

    assertThat(Files.exists(stalePng)).isFalse()
    assertThat(Files.isRegularFile(tmp.resolve("images/c_text-standard.png"))).isTrue()
  }

  @Test
  fun passed_lowSsimOrMalformedSequences_returnsFalse() {
    val images = CorpusGalleryImages("a-std.png", "a-ref.png", "a-wire.png", "a-diff.png")
    val highParity =
      codes.ingram.rcli.conformance.tier3.ImageParityResult(
        ssim = 0.995,
        meanAbsoluteDiff = 0.001,
        mismatchedPixelRatio = 0.0,
        width = 80,
        height = 40,
      )
    val lowParity = highParity.copy(ssim = 0.85)
    val base =
      CorpusGalleryEntry(
        id = "sample",
        fileName = "sample.rc",
        category = "test",
        sizeBytes = 10,
        images = images,
        parityMetrics = CorpusGalleryParity(wire = highParity),
        malformedSequences = emptyList(),
        errorMessage = null,
      )

    assertThat(base.passed(minSsim = 0.99)).isTrue()
    assertThat(base.copy(parityMetrics = CorpusGalleryParity(wire = lowParity)).passed(0.99))
      .isFalse()
    assertThat(base.copy(malformedSequences = listOf("bad APC")).passed(minSsim = 0.99)).isFalse()
  }

  @Test
  fun uniqueSafeFileStem_unsafeAndCollidingIds_sanitizesAndDeduplicates() {
    val used = HashSet<String>()
    val first = CorpusGalleryGenerator.uniqueSafeFileStem("../a/b", used)
    val second = CorpusGalleryGenerator.uniqueSafeFileStem("../a:b", used)
    val third = CorpusGalleryGenerator.uniqueSafeFileStem("...", used)

    assertThat(first).doesNotContain("..")
    assertThat(first).doesNotContain("/")
    assertThat(second).isEqualTo("${first}_2")
    assertThat(third).isEqualTo("fixture")
  }

  @Test
  fun generate_invalidArguments_throwsIllegalArgument(@TempDir tmp: Path) {
    assertFailsWith<IllegalArgumentException> { CorpusGalleryConfig(minSsim = 1.5) }
    assertFailsWith<IllegalArgumentException> {
      CorpusGalleryGenerator.generate(emptyList(), tmp, corpusLabel = "  ")
    }
  }

  @Test
  fun renderHtml_dashboardHref_rendersEscapesAndOmitsWhenNull(@TempDir tmp: Path) {
    val withRelativeLink =
      CorpusGalleryResult(
        outputDir = tmp,
        corpusLabel = "upstream",
        config = CorpusGalleryConfig(dashboardHref = "../index.html"),
        entries = emptyList(),
      )
    val relativeHtml = CorpusGalleryGenerator.renderHtml(withRelativeLink)
    assertThat(relativeHtml)
      .contains("<a class=\"back-link\" href=\"../index.html\">← Back to Conformance Dashboard</a>")

    val withHttpsAndSpecialChars =
      CorpusGalleryResult(
        outputDir = tmp,
        corpusLabel = "upstream",
        config =
          CorpusGalleryConfig(
            dashboardHref = "https://example.test/rcli/?a=1&b=\"x\"<y>",
          ),
        entries = emptyList(),
      )
    val escapedHtml = CorpusGalleryGenerator.renderHtml(withHttpsAndSpecialChars)
    assertThat(escapedHtml)
      .contains("href=\"https://example.test/rcli/?a=1&amp;b=&quot;x&quot;&lt;y&gt;\"")
    assertThat(escapedHtml).doesNotContain("b=\"x\"<y>")

    // Negative control: null dashboardHref omits the back-link completely.
    val withoutLink =
      CorpusGalleryResult(
        outputDir = tmp,
        corpusLabel = "curated",
        config = CorpusGalleryConfig(dashboardHref = null),
        entries = emptyList(),
      )
    val noLinkHtml = CorpusGalleryGenerator.renderHtml(withoutLink)
    assertThat(noLinkHtml).doesNotContain("Back to Conformance Dashboard")
    assertThat(noLinkHtml).doesNotContain("class=\"back-nav\"")
  }

  @Test
  fun config_unsafeDashboardHref_throwsIllegalArgument() {
    val unsafeHrefs =
      listOf(
        "",
        "   ",
        "javascript:alert(1)",
        "JavaScript:alert(1)",
        "  javascript:alert(1)",
        "java\nscript:alert(1)",
        "data:text/html,<script>alert(1)</script>",
        "http://example.com/dashboard",
        "https://",
        "//evil.example/phish",
        "\\\\evil.example/phish",
        "/\\evil.example/phish",
        "\\/evil.example/phish",
        "vbscript:msgbox(1)",
      )
    for (href in unsafeHrefs) {
      assertFailsWith<IllegalArgumentException>("Expected rejection for dashboardHref='$href'") {
        CorpusGalleryConfig(dashboardHref = href)
      }
    }
  }

  @Test
  fun main_galleryCommand_supportsUpstreamDirectoryAndRejectsMissing(@TempDir tmp: Path) {
    val upstreamDir = tmp.resolve("upstream")
    Files.createDirectories(upstreamDir)
    val sample = CuratedCorpusLoader.loadById("c_text")
    Files.write(upstreamDir.resolve(sample.fileName), sample.bytes())
    val manifest =
      CuratedCorpusManifest(
        sourceRepo = UpstreamCorpusSource.DEFAULT_SOURCE_REPO,
        sourcePath = UpstreamCorpusSource.DEFAULT_SOURCE_PATH,
        commitSha = UpstreamCorpusSource.DEFAULT_COMMIT_SHA,
        license = UpstreamCorpusSource.DEFAULT_LICENSE,
        entries = listOf(sample.entry),
      )
    Files.writeString(
      upstreamDir.resolve(CuratedCorpusLoader.MANIFEST_FILE_NAME),
      Json.encodeToString(CuratedCorpusManifest.serializer(), manifest),
    )

    val outDir = tmp.resolve("gallery-out")
    main(arrayOf("gallery", outDir.toString(), "true", upstreamDir.toString(), "../index.html"))

    val html = Files.readString(outDir.resolve("index.html"))
    assertThat(html).contains("Corpus: <code>upstream</code>")
    assertThat(html).contains("href=\"../index.html\"")
    assertThat(html).contains("← Back to Conformance Dashboard")
    assertThat(html).contains("c_text")
    assertThat(Files.isRegularFile(outDir.resolve("images/c_text-standard.png"))).isTrue()
    assertThat(Files.isRegularFile(outDir.resolve("images/c_text-diff.png"))).isTrue()

    val missingDir = tmp.resolve("does-not-exist")
    assertFailsWith<IllegalStateException> {
      main(arrayOf("gallery", tmp.resolve("missing-out").toString(), "true", missingDir.toString()))
    }
    assertFailsWith<IllegalArgumentException> {
      main(
        arrayOf(
          "gallery",
          tmp.resolve("unsafe-out").toString(),
          "true",
          upstreamDir.toString(),
          "javascript:alert(1)",
        ),
      )
    }
  }

  @Test
  fun generate_androidColorThemeFixture_standardAndKittyBothUseFallbackWithoutMaterialOverride(
    @TempDir tmp: Path,
  ) {
    val fallbackGreen = 0xFF00CC44.toInt()
    val wb = WireBuffer(256)
    wb.start(Operations.HEADER)
    wb.writeInt(76283905)
    wb.writeInt(2)
    wb.writeInt(0)
    wb.writeInt(3)
    for ((key, value) in
      listOf(
        Header.DOC_WIDTH to 160,
        Header.DOC_HEIGHT to 80,
        Header.DOC_PROFILES to RcProfiles.PROFILE_ANDROIDX,
      )) {
      wb.writeShort(key.toInt())
      wb.writeShort(0)
      wb.writeInt(value)
    }
    TextData.apply(wb, 10, "android")
    // Light=HOLO_BLUE_BRIGHT (4), Dark=HOLO_RED_DARK (12), fallback=green.
    ColorTheme.apply(wb, 42, 10, 4.toShort(), 12.toShort(), fallbackGreen, fallbackGreen)
    PaintData.apply(wb, PaintBundle().apply { setColorId(42) })
    DrawRect.apply(wb, 0f, 0f, 160f, 80f)
    val bytes = wb.buffer.copyOf(wb.size)
    val fixture =
      CuratedFixture(
        entry =
          CuratedFixtureEntry(
            id = "color_theme_parity",
            fileName = "color_theme_parity.rc",
            category = "synthetic",
            sizeBytes = bytes.size,
            sha256 = CuratedCorpusLoader.sha256Hex(bytes),
          ),
        bytes = bytes,
      )
    val config = CorpusGalleryConfig(metrics = TerminalMetrics(columns = 16, rows = 4))

    val result =
      CorpusGalleryGenerator.generate(
        listOf(fixture),
        tmp,
        corpusLabel = "synthetic",
        config = config,
        referenceRenderer = null,
      )

    val entry = result.entries.single()
    val stdImg =
      checkNotNull(
        ImageIO.read(
          tmp.resolve("images").resolve(checkNotNull(entry.images.standardPng)).toFile(),
        ),
      )
    val kittyImg =
      checkNotNull(
        ImageIO.read(
          tmp.resolve("images").resolve(checkNotNull(entry.images.kittyCompositedPng)).toFile(),
        ),
      )
    assertThat(stdImg.getRGB(80, 40)).isEqualTo(fallbackGreen)
    assertThat(kittyImg.getRGB(80, 40)).isEqualTo(fallbackGreen)

    // Negative control: default ANDROID_MATERIAL palette overrides ColorTheme to HOLO_RED_DARK.
    val materialPng =
      TerminalDocumentPlayer(
          profile = StandardTerminalProfile(),
          clock = FakeRemoteClock(config.initialEpochMillis),
          systemColorPalette = SystemColorPalette.ANDROID_MATERIAL,
        )
        .apply {
          setViewport(config.metrics)
          setTheme(config.theme)
          load(bytes)
        }
        .renderFrame()
        .frame
        .let { AnsiToPngRenderer.renderToPng(it, theme = config.theme) }
    val materialImg = checkNotNull(ImageIO.read(ByteArrayInputStream(materialPng)))
    assertThat(materialImg.getRGB(80, 40)).isEqualTo(0xFFCC0000.toInt())
  }
}
