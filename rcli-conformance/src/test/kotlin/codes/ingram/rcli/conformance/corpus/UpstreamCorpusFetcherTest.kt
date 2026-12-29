package codes.ingram.rcli.conformance.corpus

import com.google.common.truth.Truth.assertThat
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertFailsWith
import kotlinx.serialization.SerializationException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class UpstreamCorpusFetcherTest {
  @TempDir lateinit var tempDir: Path

  @Test
  fun fetch_withExpectedManifestAndCache_downloadsVerifiesAndReusesValidCache() {
    val alphaBytes = byteArrayOf(0x01, 0x02, 0x03, 0x04)
    val betaBytes = byteArrayOf(0x05, 0x06, 0x07, 0x08, 0x09)
    val source = UpstreamCorpusSource()
    val expected =
      CuratedCorpusManifest(
        sourceRepo = source.sourceRepo,
        sourcePath = source.sourcePath,
        commitSha = source.commitSha,
        license = source.license,
        entries =
          listOf(
            entryFor("alpha", alphaBytes),
            entryFor("beta", betaBytes),
          ),
      )

    val transport = FakeTransport(mapOf("alpha.rc" to alphaBytes, "beta.rc" to betaBytes))
    val first =
      UpstreamCorpusFetcher.fetch(
        outputDir = tempDir,
        source = source,
        expectedManifest = expected,
        transport = transport,
      )
    assertThat(first.fetchedCount).isEqualTo(2)
    assertThat(first.cachedCount).isEqualTo(0)
    assertThat(transport.downloadedUrls)
      .containsExactly(source.rawFileUrl("alpha.rc"), source.rawFileUrl("beta.rc"))
      .inOrder()

    val verified = UpstreamCorpusFetcher.verifyDirectory(tempDir)
    assertThat(verified.map { it.id }).containsExactly("alpha", "beta").inOrder()
    assertThat(verified[0].bytes()).isEqualTo(alphaBytes)
    assertThat(verified[1].bytes()).isEqualTo(betaBytes)

    // Negative control: second fetch with failing transport succeeds via SHA-256 cache hit.
    val second =
      UpstreamCorpusFetcher.fetch(
        outputDir = tempDir,
        source = source,
        expectedManifest = expected,
        transport = FailingTransport,
      )
    assertThat(second.fetchedCount).isEqualTo(0)
    assertThat(second.cachedCount).isEqualTo(2)
  }

  @Test
  fun fetch_sha256Mismatch_throwsIllegalStateWithoutWritingCorruptFile() {
    val expectedBytes = byteArrayOf(0x10, 0x20, 0x30, 0x40)
    val tamperedBytes = byteArrayOf(0x10, 0x20, 0x30, 0x41)
    val source = UpstreamCorpusSource()
    val manifest =
      CuratedCorpusManifest(
        sourceRepo = source.sourceRepo,
        sourcePath = source.sourcePath,
        commitSha = source.commitSha,
        license = source.license,
        entries = listOf(entryFor("tampered", expectedBytes)),
      )

    val error =
      assertFailsWith<IllegalStateException> {
        UpstreamCorpusFetcher.fetch(
          outputDir = tempDir,
          source = source,
          expectedManifest = manifest,
          transport = FakeTransport(mapOf("tampered.rc" to tamperedBytes)),
        )
      }
    assertThat(error.message).contains("SHA-256 mismatch")
    assertThat(Files.exists(tempDir.resolve("tampered.rc"))).isFalse()
    assertThat(Files.exists(tempDir.resolve(CuratedCorpusLoader.MANIFEST_FILE_NAME))).isFalse()
  }

  @Test
  fun fetch_discoveredListingMode_writesSortedManifestAndReusesSameCommitCache() {
    val zetaBytes = byteArrayOf(0x21, 0x22)
    val alphaBytes = byteArrayOf(0x11, 0x12, 0x13)
    val source = UpstreamCorpusSource()
    val transport = FakeTransport(mapOf("zeta.rc" to zetaBytes, "alpha.rc" to alphaBytes))

    val first =
      UpstreamCorpusFetcher.fetch(outputDir = tempDir, source = source, transport = transport)
    assertThat(first.fetchedCount).isEqualTo(2)
    assertThat(first.cachedCount).isEqualTo(0)
    assertThat(first.manifest.entries.map { it.id }).containsExactly("alpha", "zeta").inOrder()

    val verified = UpstreamCorpusFetcher.verifyDirectory(tempDir)
    assertThat(verified.map { it.id }).containsExactly("alpha", "zeta").inOrder()

    // Re-running discovery for same commit hits cache without downloading payloads again.
    val listOnlyTransport =
      object : UpstreamHttpTransport {
        override fun listRcFiles(source: UpstreamCorpusSource): List<String> =
          listOf("zeta.rc", "alpha.rc")

        override fun downloadFile(url: String): ByteArray =
          error("Should not download cached file $url")
      }
    val second =
      UpstreamCorpusFetcher.fetch(
        outputDir = tempDir,
        source = source,
        transport = listOnlyTransport,
      )
    assertThat(second.fetchedCount).isEqualTo(0)
    assertThat(second.cachedCount).isEqualTo(2)
  }

  @Test
  fun verifyDirectory_corruptManifestTamperedOrMissingFile_throwsExpectedErrors() {
    // 1. Missing manifest.
    assertFailsWith<IllegalStateException> { UpstreamCorpusFetcher.verifyDirectory(tempDir) }

    // 2. Corrupt JSON manifest.
    val manifestPath = tempDir.resolve(CuratedCorpusLoader.MANIFEST_FILE_NAME)
    Files.writeString(manifestPath, "{not-json")
    assertFailsWith<SerializationException> { UpstreamCorpusFetcher.verifyDirectory(tempDir) }

    // 3. Manifest with path traversal filename rejected before reading disk.
    val traversalJson =
      """
      {
        "sourceRepo": "${UpstreamCorpusSource.DEFAULT_SOURCE_REPO}",
        "sourcePath": "${UpstreamCorpusSource.DEFAULT_SOURCE_PATH}",
        "commitSha": "${UpstreamCorpusSource.DEFAULT_COMMIT_SHA}",
        "license": "Apache-2.0",
        "entries": [
          {
            "id": "evil",
            "fileName": "../evil.rc",
            "category": "upstream",
            "sizeBytes": 4,
            "sha256": "${CuratedCorpusLoader.sha256Hex(byteArrayOf(1, 2, 3, 4))}"
          }
        ]
      }
      """
        .trimIndent()
    Files.writeString(manifestPath, traversalJson)
    assertFailsWith<IllegalArgumentException> { UpstreamCorpusFetcher.verifyDirectory(tempDir) }

    // 4. Valid manifest with missing .rc file, then tampered .rc file.
    val goodBytes = byteArrayOf(1, 2, 3, 4)
    val transport = FakeTransport(mapOf("sample.rc" to goodBytes))
    UpstreamCorpusFetcher.fetch(outputDir = tempDir, transport = transport)
    Files.delete(tempDir.resolve("sample.rc"))
    assertFailsWith<IllegalStateException> { UpstreamCorpusFetcher.verifyDirectory(tempDir) }

    Files.write(tempDir.resolve("sample.rc"), byteArrayOf(1, 2, 3, 9))
    val tamperErr =
      assertFailsWith<IllegalStateException> { UpstreamCorpusFetcher.verifyDirectory(tempDir) }
    assertThat(tamperErr.message).contains("SHA-256 mismatch")
  }

  @Test
  fun loadOptionalUpstreamCorpus_disabledVsEnabled_skipsOfflineAndVerifiesWhenEnabled() {
    val missingDir = tempDir.resolve("does-not-exist")

    // Negative control: disabled (default ./gradlew check) never touches disk or network.
    assertThat(UpstreamCorpusFetcher.loadOptionalUpstreamCorpus(missingDir, enabled = false))
      .isEmpty()

    // Negative control: enabled with missing directory fails with actionable message.
    val missingErr =
      assertFailsWith<IllegalStateException> {
        UpstreamCorpusFetcher.loadOptionalUpstreamCorpus(missingDir, enabled = true)
      }
    assertThat(missingErr.message).contains(":rcli-conformance:fetchUpstreamCorpus")

    // Positive: enabled with populated directory returns verified fixtures.
    val sampleBytes = byteArrayOf(0x41, 0x42, 0x43)
    UpstreamCorpusFetcher.fetch(
      outputDir = missingDir,
      transport = FakeTransport(mapOf("demo.rc" to sampleBytes)),
    )
    val loaded = UpstreamCorpusFetcher.loadOptionalUpstreamCorpus(missingDir, enabled = true)
    assertThat(loaded.map { it.id }).containsExactly("demo")
    assertThat(loaded.single().bytes()).isEqualTo(sampleBytes)
  }

  @Test
  fun source_invalidCommitRepoOrFileName_throwsIllegalArgument() {
    assertFailsWith<IllegalArgumentException> { UpstreamCorpusSource(commitSha = "not-a-sha") }
    assertFailsWith<IllegalArgumentException> {
      UpstreamCorpusSource(sourceRepo = "https://example.com/other/repo")
    }
    assertFailsWith<IllegalArgumentException> {
      UpstreamCorpusSource(sourcePath = "../escape/raw")
    }
    val validSource = UpstreamCorpusSource()
    assertFailsWith<IllegalArgumentException> { validSource.rawFileUrl("../evil.rc") }
    assertFailsWith<IllegalArgumentException> { validSource.rawFileUrl("notes.txt") }
  }

  @Test
  fun loadOptionalUpstreamCorpus_gradleSystemProperties_wiresFullCorpusOptIn() {
    assertThat(UpstreamCorpusFetcher.configuredCorpusDir()).isNotNull()
    val fixtures = UpstreamCorpusFetcher.loadOptionalUpstreamCorpus()
    if (UpstreamCorpusFetcher.isFullCorpusEnabled()) {
      assertThat(fixtures).isNotEmpty()
    } else {
      assertThat(fixtures).isEmpty()
    }
  }

  private fun entryFor(id: String, bytes: ByteArray): CuratedFixtureEntry =
    CuratedFixtureEntry(
      id = id,
      fileName = "$id.rc",
      category = UpstreamCorpusFetcher.DEFAULT_CATEGORY,
      sizeBytes = bytes.size,
      sha256 = CuratedCorpusLoader.sha256Hex(bytes),
    )

  private class FakeTransport(private val files: Map<String, ByteArray>) : UpstreamHttpTransport {
    val downloadedUrls: MutableList<String> = mutableListOf()

    override fun listRcFiles(source: UpstreamCorpusSource): List<String> = files.keys.toList()

    override fun downloadFile(url: String): ByteArray {
      downloadedUrls.add(url)
      val fileName = url.substringAfterLast('/')
      return requireNotNull(files[fileName]) { "Unexpected URL $url" }.copyOf()
    }
  }

  private object FailingTransport : UpstreamHttpTransport {
    override fun listRcFiles(source: UpstreamCorpusSource): List<String> =
      error("Network listing should not be called")

    override fun downloadFile(url: String): ByteArray =
      error("Network download should not be called for $url")
  }
}
