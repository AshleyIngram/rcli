package codes.ingram.rcli.conformance.corpus

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.RemoteComposeBuffer
import androidx.compose.remote.core.operations.Theme
import codes.ingram.rcli.conformance.tier1.FakeRemoteClock
import codes.ingram.rcli.conformance.tier1.ReferenceHeadlessRemoteContext
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.test.assertFailsWith
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class CuratedCorpusLoaderTest {
  @Test
  fun loadManifest_bundledCorpus_hasPinnedMetadataNoticeAndAllCategories() {
    val manifest = CuratedCorpusLoader.loadManifest()

    assertThat(manifest.sourceRepo).isEqualTo("https://github.com/androidx/androidx")
    assertThat(manifest.sourcePath)
      .isEqualTo("compose/remote/integration-tests/player-view-demos/src/main/res/raw")
    assertThat(manifest.commitSha).isEqualTo(PINNED_COMMIT_SHA)
    assertThat(manifest.license).isEqualTo("Apache-2.0")
    assertThat(manifest.entries).hasSize(EXPECTED_CORPUS_SIZE)

    val ids = manifest.entries.map { it.id }
    val fileNames = manifest.entries.map { it.fileName }
    assertThat(ids.toSet()).hasSize(EXPECTED_CORPUS_SIZE)
    assertThat(fileNames.toSet()).hasSize(EXPECTED_CORPUS_SIZE)
    assertThat(ids).contains("pie_chart")
    assertThat(fileNames).contains("pie_chart.rc")

    val categories = manifest.entries.map { it.category }.toSet()
    assertThat(categories).containsExactly("layout", "modifier", "text", "expression", "canvas")

    // Entries list returned by manifest must be unmodifiable.
    assertFailsWith<UnsupportedOperationException> {
      (manifest.entries as MutableList<*>).clear()
    }

    // Apache-2.0 attribution NOTICE.txt must be bundled alongside MANIFEST.json.
    val noticePath =
      "${CuratedCorpusLoader.DEFAULT_RESOURCE_ROOT}/${CuratedCorpusLoader.NOTICE_FILE_NAME}"
    val noticeText =
      checkNotNull(CuratedCorpusLoader::class.java.classLoader.getResourceAsStream(noticePath)) {
          "Missing $noticePath on classpath"
        }
        .bufferedReader(Charsets.UTF_8)
        .use { it.readText() }
    assertThat(noticeText).contains("Apache License, Version 2.0")
    assertThat(noticeText).contains(PINNED_COMMIT_SHA)
    assertThat(noticeText).contains("Android Open Source Project")
  }

  @Test
  fun loadAll_bundledCorpus_verifiesDigestsAndIsolatesDefensiveCopies() {
    val fixtures = CuratedCorpusLoader.loadAll()

    assertThat(fixtures).hasSize(EXPECTED_CORPUS_SIZE)
    assertFailsWith<UnsupportedOperationException> {
      (fixtures as MutableList<*>).clear()
    }

    for (fixture in fixtures) {
      val payload = fixture.bytes()
      assertThat(payload.size).isEqualTo(fixture.sizeBytes)
      assertThat(CuratedCorpusLoader.sha256Hex(payload)).isEqualTo(fixture.sha256)
    }

    // Defensive copy checks: mutating returned bytes or constructor input cannot corrupt payload.
    val sample = fixtures.first()
    val original = sample.bytes()
    val mutatedOut = sample.bytes()
    mutatedOut[0] = (mutatedOut[0].toInt() xor 0xFF).toByte()
    assertThat(sample.bytes()).isEqualTo(original)

    val mutableInput = original.copyOf()
    val constructed = CuratedFixture(sample.entry, mutableInput)
    mutableInput[0] = (mutableInput[0].toInt() xor 0xFF).toByte()
    assertThat(constructed.bytes()).isEqualTo(original)
  }

  @Test
  fun loadAll_runtimeInflationAndPaint_succeedsForAllTwentyFiveFixtures() {
    val fixtures = CuratedCorpusLoader.loadAll()
    assertThat(fixtures).hasSize(EXPECTED_CORPUS_SIZE)

    val failures = mutableListOf<String>()
    for (fixture in fixtures) {
      val result = runCatching { inflateMeasureAndPaint(fixture) }
      result.fold(
        onSuccess = { document ->
          if (document.operations.isEmpty()) {
            failures += "${fixture.fileName}: inflated with empty operations list"
          }
        },
        onFailure = { error ->
          failures += "${fixture.fileName}: ${error::class.simpleName}: ${error.message}"
        },
      )
    }
    assertThat(failures).isEmpty()
  }

  @Test
  fun loadById_knownAndUnknownIds_returnsMatchingFixtureOrThrows() {
    val pieChart = CuratedCorpusLoader.loadById("pie_chart")
    val fromAll = CuratedCorpusLoader.loadAll().first { it.id == "pie_chart" }

    assertThat(pieChart).isEqualTo(fromAll)
    assertThat(pieChart.fileName).isEqualTo("pie_chart.rc")
    assertThat(pieChart.category).isEqualTo("canvas")
    assertThat(pieChart.bytes()).isEqualTo(fromAll.bytes())

    // Negative controls: unknown and blank IDs must fail cleanly.
    assertFailsWith<IllegalArgumentException> {
      CuratedCorpusLoader.loadById("nonexistent_fixture")
    }
    assertFailsWith<IllegalArgumentException> { CuratedCorpusLoader.loadById("   ") }
  }

  @Test
  fun verifyEntryBytes_matchingTamperedAndTruncated_enforcesSizeAndSha256() {
    val payload = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
    val entry =
      CuratedFixtureEntry(
        id = "sample",
        fileName = "sample.rc",
        category = "layout",
        sizeBytes = payload.size,
        sha256 = CuratedCorpusLoader.sha256Hex(payload),
      )

    // Positive control: exact bytes verify cleanly.
    CuratedCorpusLoader.verifyEntryBytes(entry, payload)

    // Negative control 1: single-bit flip with identical length triggers SHA-256 mismatch.
    val flipped = payload.copyOf().apply { this[3] = (this[3].toInt() xor 0x01).toByte() }
    val hashFailure =
      assertFailsWith<IllegalStateException> {
        CuratedCorpusLoader.verifyEntryBytes(entry, flipped)
      }
    assertThat(hashFailure).hasMessageThat().contains("SHA-256 mismatch")

    // Negative control 2: truncated payload triggers size mismatch.
    val truncated = payload.copyOf(payload.size - 1)
    val sizeFailure =
      assertFailsWith<IllegalStateException> {
        CuratedCorpusLoader.verifyEntryBytes(entry, truncated)
      }
    assertThat(sizeFailure).hasMessageThat().contains("Size mismatch")
  }

  @Test
  fun loadAll_tamperedResourceOnClasspath_throwsIllegalStateException(@TempDir tempDir: Path) {
    val validBytes = byteArrayOf(10, 20, 30, 40, 50)
    val entry =
      CuratedFixtureEntry(
        id = "synthetic_one",
        fileName = "synthetic_one.rc",
        category = "layout",
        sizeBytes = validBytes.size,
        sha256 = CuratedCorpusLoader.sha256Hex(validBytes),
      )
    val corpusDir = writeTempCorpus(tempDir, listOf(entry), mapOf(entry.fileName to validBytes))

    // Positive control: untouched temp corpus loads cleanly through an isolated URLClassLoader.
    isolatedClassLoader(tempDir).use { loader ->
      val loaded = CuratedCorpusLoader.loadAll(classLoader = loader)
      assertThat(loaded).hasSize(1)
      assertThat(loaded.single().bytes()).isEqualTo(validBytes)
    }

    // Negative control 1: single-bit flip in .rc file on disk fails SHA-256 verification.
    val flipped = validBytes.copyOf().apply { this[0] = (this[0].toInt() xor 0x01).toByte() }
    Files.write(corpusDir.resolve(entry.fileName), flipped)
    isolatedClassLoader(tempDir).use { loader ->
      val ex = assertFailsWith<IllegalStateException> { CuratedCorpusLoader.loadAll(loader) }
      assertThat(ex).hasMessageThat().contains("SHA-256 mismatch")
      val byIdEx =
        assertFailsWith<IllegalStateException> { CuratedCorpusLoader.loadById(entry.id, loader) }
      assertThat(byIdEx).hasMessageThat().contains("SHA-256 mismatch")
    }

    // Negative control 2: truncated .rc file on disk fails size verification.
    Files.write(corpusDir.resolve(entry.fileName), validBytes.copyOf(validBytes.size - 1))
    isolatedClassLoader(tempDir).use { loader ->
      val ex = assertFailsWith<IllegalStateException> { CuratedCorpusLoader.loadAll(loader) }
      assertThat(ex).hasMessageThat().contains("Size mismatch")
    }
  }

  @Test
  fun loadAll_missingManifestOrFixtureResource_throwsIllegalStateException(@TempDir tempDir: Path) {
    // Negative control 1: empty classpath missing MANIFEST.json.
    isolatedClassLoader(tempDir).use { loader ->
      val ex = assertFailsWith<IllegalStateException> { CuratedCorpusLoader.loadAll(loader) }
      assertThat(ex).hasMessageThat().contains(CuratedCorpusLoader.MANIFEST_FILE_NAME)
    }

    // Negative control 2: manifest present, but referenced .rc file is absent.
    val missingEntry =
      CuratedFixtureEntry(
        id = "ghost",
        fileName = "ghost.rc",
        category = "layout",
        sizeBytes = 4,
        sha256 = CuratedCorpusLoader.sha256Hex(byteArrayOf(1, 2, 3, 4)),
      )
    writeTempCorpus(tempDir, listOf(missingEntry), emptyMap())
    isolatedClassLoader(tempDir).use { loader ->
      val ex = assertFailsWith<IllegalStateException> { CuratedCorpusLoader.loadAll(loader) }
      assertThat(ex).hasMessageThat().contains("ghost.rc")
    }
  }

  @Test
  fun loadManifest_invalidOrPaddedResourceRoot_rejectsUnsafeAndNormalizesSlashes() {
    // Positive control: leading/trailing slashes around a valid root normalize cleanly.
    val normalized = CuratedCorpusLoader.loadManifest(resourceRoot = "/corpus/curated/")
    assertThat(normalized.entries).hasSize(EXPECTED_CORPUS_SIZE)

    // Negative controls: blank, path-traversal, dot-segment, whitespace-padded, empty-segment,
    // and backslash roots are rejected.
    val invalidRoots =
      listOf(
        "",
        "   ",
        "/",
        "   /   ",
        " /corpus/curated ",
        "corpus/ /curated",
        ".",
        "./corpus/curated",
        "corpus/./curated",
        "../corpus",
        "corpus/../curated",
        "corpus//curated",
        "corpus\\curated",
      )
    for (root in invalidRoots) {
      assertFailsWith<IllegalArgumentException> {
        CuratedCorpusLoader.loadManifest(resourceRoot = root)
      }
    }
  }

  @Test
  fun parseManifest_invalidMetadataOrEntries_throwsIllegalArgumentException() {
    val validEntry =
      CuratedFixtureEntry(
        id = "a",
        fileName = "a.rc",
        category = "layout",
        sizeBytes = 16,
        sha256 = "0".repeat(64),
      )
    val base =
      CuratedCorpusManifest(
        sourceRepo = "https://github.com/androidx/androidx",
        sourcePath = "compose/remote/raw",
        commitSha = PINNED_COMMIT_SHA,
        license = "Apache-2.0",
        entries = listOf(validEntry),
      )

    // Positive control: base manifest parses cleanly.
    assertThat(CuratedCorpusLoader.parseManifest(encodeManifest(base)).entries).hasSize(1)

    val invalidManifests =
      listOf(
        base.copy(sourceRepo = "   "),
        base.copy(sourcePath = ""),
        base.copy(license = ""),
        base.copy(commitSha = "12345"),
        base.copy(commitSha = PINNED_COMMIT_SHA.uppercase(Locale.ROOT)),
        base.copy(entries = emptyList()),
        base.copy(entries = listOf(validEntry, validEntry.copy(fileName = "b.rc"))),
        base.copy(entries = listOf(validEntry, validEntry.copy(id = "b"))),
        base.copy(entries = listOf(validEntry.copy(fileName = "../evil.rc"))),
        base.copy(entries = listOf(validEntry.copy(fileName = "sub/a.rc"))),
        base.copy(entries = listOf(validEntry.copy(fileName = "sub\\a.rc"))),
        base.copy(entries = listOf(validEntry.copy(fileName = "a.bin"))),
        base.copy(entries = listOf(validEntry.copy(sizeBytes = 0))),
        base.copy(entries = listOf(validEntry.copy(sizeBytes = -5))),
        base.copy(entries = listOf(validEntry.copy(sha256 = "abc123"))),
        base.copy(entries = listOf(validEntry.copy(sha256 = "A".repeat(64)))),
      )

    for (invalid in invalidManifests) {
      assertFailsWith<IllegalArgumentException> {
        CuratedCorpusLoader.parseManifest(encodeManifest(invalid))
      }
    }
  }

  @Test
  fun sha256Hex_knownVectorsUnderNonRootLocale_returnsLowercaseHex() {
    val previousLocale = Locale.getDefault()
    try {
      Locale.setDefault(Locale.forLanguageTag("tr-TR"))
      assertThat(CuratedCorpusLoader.sha256Hex(ByteArray(0)))
        .isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")
      assertThat(CuratedCorpusLoader.sha256Hex("abc".toByteArray(Charsets.UTF_8)))
        .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
    } finally {
      Locale.setDefault(previousLocale)
    }
  }
}

private const val PINNED_COMMIT_SHA = "13e7013850f615435d01ea600f88d8096bb22da6"
private const val EXPECTED_CORPUS_SIZE = 25
private const val FALLBACK_VIEWPORT_PX = 400f

private val testJson = Json { prettyPrint = true }

private fun encodeManifest(manifest: CuratedCorpusManifest): String =
  testJson.encodeToString(manifest)

private fun writeTempCorpus(
  tempDir: Path,
  entries: List<CuratedFixtureEntry>,
  files: Map<String, ByteArray>,
): Path {
  val corpusDir = tempDir.resolve(CuratedCorpusLoader.DEFAULT_RESOURCE_ROOT)
  Files.createDirectories(corpusDir)
  val manifest =
    CuratedCorpusManifest(
      sourceRepo = "https://github.com/androidx/androidx",
      sourcePath = "compose/remote/raw",
      commitSha = PINNED_COMMIT_SHA,
      license = "Apache-2.0",
      entries = entries,
    )
  Files.writeString(
    corpusDir.resolve(CuratedCorpusLoader.MANIFEST_FILE_NAME),
    encodeManifest(manifest),
    Charsets.UTF_8,
  )
  for ((fileName, bytes) in files) {
    Files.write(corpusDir.resolve(fileName), bytes)
  }
  return corpusDir
}

private fun isolatedClassLoader(tempDir: Path): URLClassLoader =
  URLClassLoader(arrayOf(tempDir.toUri().toURL()), null)

private fun inflateMeasureAndPaint(fixture: CuratedFixture): CoreDocument {
  val clock = FakeRemoteClock()
  val buffer = RemoteComposeBuffer.fromInputStream(ByteArrayInputStream(fixture.bytes()))
  val document = CoreDocument(clock)
  document.initFromBuffer(buffer)
  val context = ReferenceHeadlessRemoteContext(clock)
  val paintContext = RecordingPaintContext(context)
  context.setPaintContext(paintContext)
  document.initializeContext(context)
  val width = if (document.width > 0) document.width.toFloat() else FALLBACK_VIEWPORT_PX
  val height = if (document.height > 0) document.height.toFloat() else FALLBACK_VIEWPORT_PX
  document.measure(context, 0f, width, 0f, height)
  document.paint(context, Theme.UNSPECIFIED)
  if (document.rootLayoutComponent?.needsMeasure() == true) {
    document.measure(context, 0f, width, 0f, height)
    document.paint(context, Theme.UNSPECIFIED)
  }
  return document
}
