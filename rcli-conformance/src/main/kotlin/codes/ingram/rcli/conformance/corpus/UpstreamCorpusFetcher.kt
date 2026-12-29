package codes.ingram.rcli.conformance.corpus

import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.util.Collections
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Pinned upstream GitHub repository coordinates for RemoteCompose `.rc` conformance fixtures.
 *
 * Defaults match the curated corpus commit in [CuratedCorpusLoader.MANIFEST_FILE_NAME].
 */
data class UpstreamCorpusSource(
  val sourceRepo: String = DEFAULT_SOURCE_REPO,
  val sourcePath: String = DEFAULT_SOURCE_PATH,
  val commitSha: String = DEFAULT_COMMIT_SHA,
  val license: String = DEFAULT_LICENSE,
) {
  private val ownerRepo: String

  init {
    require(sourceRepo.isNotBlank()) { "sourceRepo must not be blank" }
    require(sourcePath.isNotBlank() && !sourcePath.contains('\\') && !sourcePath.contains("..")) {
      "sourcePath must be a clean relative path, was '$sourcePath'"
    }
    require(COMMIT_SHA_REGEX.matches(commitSha)) {
      "commitSha must be 40 lowercase hex characters, was '$commitSha'"
    }
    require(license.isNotBlank()) { "license must not be blank" }
    ownerRepo = extractGitHubOwnerRepo(sourceRepo)
  }

  /** Returns the GitHub Contents API URL listing files at [sourcePath] for [commitSha]. */
  fun treeListingUrl(): String =
    "https://api.github.com/repos/$ownerRepo/contents/${sourcePath.trim('/')}?ref=$commitSha"

  /** Returns the pinned raw download URL for a safe relative `.rc` [fileName]. */
  fun rawFileUrl(fileName: String): String {
    require(SAFE_RC_FILE_REGEX.matches(fileName)) {
      "fileName must be a safe relative .rc filename, was '$fileName'"
    }
    return "https://raw.githubusercontent.com/$ownerRepo/$commitSha/" +
      "${sourcePath.trim('/')}/$fileName"
  }

  companion object {
    const val DEFAULT_SOURCE_REPO: String = "https://github.com/androidx/androidx"
    const val DEFAULT_SOURCE_PATH: String =
      "compose/remote/integration-tests/player-view-demos/src/main/res/raw"
    const val DEFAULT_COMMIT_SHA: String = "13e7013850f615435d01ea600f88d8096bb22da6"
    const val DEFAULT_LICENSE: String = "Apache-2.0"

    private val COMMIT_SHA_REGEX: Regex = Regex("^[0-9a-f]{40}$")
    private val SAFE_RC_FILE_REGEX: Regex = Regex("^[A-Za-z0-9][A-Za-z0-9._-]*\\.rc$")
    private val GITHUB_REPO_REGEX: Regex =
      Regex("^https://github\\.com/([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)/?$")

    private fun extractGitHubOwnerRepo(repoUrl: String): String {
      val match =
        requireNotNull(GITHUB_REPO_REGEX.matchEntire(repoUrl.trim())) {
          "sourceRepo must be an https://github.com/<owner>/<repo> URL, was '$repoUrl'"
        }
      return match.groupValues[1].removeSuffix(".git")
    }
  }
}

/** Injectable transport for discovering and downloading upstream `.rc` fixtures. */
interface UpstreamHttpTransport {
  /** Lists safe relative `*.rc` filenames available at [source]. */
  fun listRcFiles(source: UpstreamCorpusSource): List<String>

  /** Downloads raw bytes from [url], throwing [IOException] on non-200 responses. */
  fun downloadFile(url: String): ByteArray
}

/** Summary of an [UpstreamCorpusFetcher.fetch] execution. */
data class UpstreamFetchResult(
  val outputDir: Path,
  val manifest: CuratedCorpusManifest,
  val fetchedCount: Int,
  val cachedCount: Int,
)

/**
 * Default [UpstreamHttpTransport] backed by JDK [HttpClient] with bounded timeouts, optional
 * `GITHUB_TOKEN` bearer authentication (restricted to GitHub hosts), and bounded exponential
 * backoff retries on transient HTTP `429`/`5xx` responses.
 */
class JavaHttpUpstreamTransport(
  private val timeout: Duration = Duration.ofSeconds(30),
  private val client: HttpClient =
    HttpClient.newBuilder()
      .connectTimeout(timeout)
      .followRedirects(HttpClient.Redirect.NORMAL)
      .build(),
  githubToken: String? = System.getenv("GITHUB_TOKEN"),
  private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
  private val initialBackoffMs: Long = DEFAULT_INITIAL_BACKOFF_MS,
  private val sleeper: (Long) -> Unit = Thread::sleep,
) : UpstreamHttpTransport {
  private val json: Json = Json { ignoreUnknownKeys = true }
  private val normalizedToken: String? = githubToken?.trim()?.takeIf { it.isNotEmpty() }

  init {
    require(maxAttempts >= 1) { "maxAttempts must be >= 1, was $maxAttempts" }
    require(initialBackoffMs >= 0L) { "initialBackoffMs must be >= 0, was $initialBackoffMs" }
  }

  override fun listRcFiles(source: UpstreamCorpusSource): List<String> {
    val body =
      getBytes(source.treeListingUrl(), "application/vnd.github+json").toString(Charsets.UTF_8)
    val items = json.decodeFromString(ListSerializer(GitHubContentItem.serializer()), body)
    return items
      .asSequence()
      .filter { it.type == "file" && it.name.endsWith(".rc") }
      .map { it.name }
      .sorted()
      .toList()
  }

  override fun downloadFile(url: String): ByteArray = getBytes(url, "application/octet-stream")

  internal fun buildRequest(url: String, accept: String): HttpRequest {
    val uri = URI.create(url)
    val builder =
      HttpRequest.newBuilder(uri)
        .timeout(timeout)
        .header("Accept", accept)
        .header("User-Agent", "rcli-conformance-corpus-fetcher")
    val token = normalizedToken
    if (token != null && isGitHubHttpsUri(uri)) {
      builder.header("Authorization", "Bearer $token")
    }
    return builder.GET().build()
  }

  private fun getBytes(url: String, accept: String): ByteArray {
    val request = buildRequest(url, accept)
    var lastStatus = -1
    var backoffMs = initialBackoffMs.coerceAtMost(MAX_BACKOFF_MS)
    for (attempt in 1..maxAttempts) {
      val response = client.send(request, HttpResponse.BodyHandlers.ofByteArray())
      val status = response.statusCode()
      if (status == HTTP_OK) return response.body()
      lastStatus = status
      if (attempt == maxAttempts || !isRetryableStatus(status)) break
      val retryAfterMs =
        parseRetryAfterMs(response.headers().firstValue("Retry-After").orElse(null))
      val delayMs = (retryAfterMs ?: backoffMs).coerceAtMost(MAX_BACKOFF_MS)
      if (delayMs > 0L) sleeper(delayMs)
      backoffMs = (backoffMs * 2L).coerceAtMost(MAX_BACKOFF_MS)
    }
    throw IOException("HTTP $lastStatus fetching $url")
  }

  @Serializable private data class GitHubContentItem(val name: String, val type: String)

  private companion object {
    const val HTTP_OK: Int = 200
    const val HTTP_TOO_MANY_REQUESTS: Int = 429
    const val HTTP_INTERNAL_ERROR: Int = 500
    const val HTTP_BAD_GATEWAY: Int = 502
    const val HTTP_SERVICE_UNAVAILABLE: Int = 503
    const val HTTP_GATEWAY_TIMEOUT: Int = 504
    const val DEFAULT_MAX_ATTEMPTS: Int = 4
    const val DEFAULT_INITIAL_BACKOFF_MS: Long = 500L
    const val MAX_BACKOFF_MS: Long = 10_000L
    const val MILLIS_PER_SECOND: Long = 1_000L

    val GITHUB_HOSTS: Set<String> =
      setOf("api.github.com", "raw.githubusercontent.com", "github.com")

    fun isGitHubHttpsUri(uri: URI): Boolean =
      uri.scheme.equals("https", ignoreCase = true) &&
        uri.host != null &&
        uri.host.lowercase() in GITHUB_HOSTS

    fun isRetryableStatus(status: Int): Boolean =
      status == HTTP_TOO_MANY_REQUESTS ||
        status == HTTP_INTERNAL_ERROR ||
        status == HTTP_BAD_GATEWAY ||
        status == HTTP_SERVICE_UNAVAILABLE ||
        status == HTTP_GATEWAY_TIMEOUT

    fun parseRetryAfterMs(raw: String?): Long? {
      val seconds = raw?.trim()?.toLongOrNull() ?: return null
      if (seconds < 0L) return null
      return (seconds.coerceAtMost(MAX_BACKOFF_MS / MILLIS_PER_SECOND)) * MILLIS_PER_SECOND
    }
  }
}

/**
 * Fetches, caches, and SHA-256 verifies pinned upstream AndroidX RemoteCompose `.rc` fixtures into
 * a local directory (typically `build/upstream-corpus/`) and provides opt-in `-PfullCorpus=true`
 * discovery for conformance tests without requiring network access during normal `./gradlew check`.
 */
object UpstreamCorpusFetcher {
  const val FULL_CORPUS_PROPERTY: String = "rcli.fullCorpus"
  const val UPSTREAM_CORPUS_DIR_PROPERTY: String = "rcli.upstreamCorpusDir"
  const val DEFAULT_CATEGORY: String = "upstream"

  private val prettyJson: Json = Json { prettyPrint = true }

  /**
   * Fetches upstream `.rc` fixtures into [outputDir] with SHA-256 verification.
   *
   * When [expectedManifest] is supplied, every entry's downloaded (or cached) payload is verified
   * against its expected byte length and SHA-256 before writing; any mismatch throws
   * [IllegalStateException] without writing corrupt bytes. When [expectedManifest] is `null`,
   * `*.rc` files are discovered from [source] via [transport], reusing locally verified cached
   * files if an existing `MANIFEST.json` matches [UpstreamCorpusSource.commitSha].
   */
  fun fetch(
    outputDir: Path,
    source: UpstreamCorpusSource = UpstreamCorpusSource(),
    expectedManifest: CuratedCorpusManifest? = null,
    transport: UpstreamHttpTransport = JavaHttpUpstreamTransport(),
  ): UpstreamFetchResult {
    Files.createDirectories(outputDir)
    return if (expectedManifest != null) {
      fetchPinnedManifest(outputDir, source, expectedManifest, transport)
    } else {
      fetchDiscoveredCorpus(outputDir, source, transport)
    }
  }

  /**
   * Loads and SHA-256 verifies every `.rc` fixture listed in `MANIFEST.json` under [corpusDir].
   *
   * @throws IllegalStateException if the manifest or any `.rc` file is missing or fails SHA-256 /
   *   size verification.
   * @throws IllegalArgumentException if the manifest contains invalid provenance or unsafe paths.
   */
  fun verifyDirectory(corpusDir: Path): List<CuratedFixture> {
    val manifestPath = corpusDir.resolve(CuratedCorpusLoader.MANIFEST_FILE_NAME)
    check(Files.isRegularFile(manifestPath)) {
      "Missing upstream corpus manifest at $manifestPath"
    }
    val manifest = CuratedCorpusLoader.parseManifest(Files.readString(manifestPath))
    val normalizedRoot = corpusDir.toAbsolutePath().normalize()
    val fixtures =
      manifest.entries.map { entry ->
        val filePath = resolveSafeChild(normalizedRoot, entry.fileName)
        check(Files.isRegularFile(filePath)) {
          "Missing upstream corpus fixture '${entry.id}' at $filePath"
        }
        CuratedFixture(entry, Files.readAllBytes(filePath))
      }
    return Collections.unmodifiableList(fixtures)
  }

  /** Returns `true` iff `-Drcli.fullCorpus=true` (wired from `-PfullCorpus=true`) is active. */
  fun isFullCorpusEnabled(): Boolean =
    System.getProperty(FULL_CORPUS_PROPERTY)?.equals("true", ignoreCase = true) == true

  /**
   * Returns the configured upstream corpus directory from system properties, or `null` if unset.
   */
  fun configuredCorpusDir(): Path? =
    System.getProperty(UPSTREAM_CORPUS_DIR_PROPERTY)
      ?.trim()
      ?.takeIf { it.isNotEmpty() }
      ?.let(Path::of)

  /**
   * Returns verified upstream fixtures when [enabled] is `true`, or an empty list without touching
   * disk or network when [enabled] is `false`.
   */
  fun loadOptionalUpstreamCorpus(
    corpusDir: Path? = configuredCorpusDir(),
    enabled: Boolean = isFullCorpusEnabled(),
  ): List<CuratedFixture> {
    if (!enabled) return emptyList()
    check(corpusDir != null && Files.isDirectory(corpusDir)) {
      "Full upstream corpus enabled (-PfullCorpus=true) but directory is missing: $corpusDir. " +
        "Run './gradlew :rcli-conformance:fetchUpstreamCorpus' first."
    }
    return verifyDirectory(corpusDir)
  }

  private fun fetchPinnedManifest(
    outputDir: Path,
    source: UpstreamCorpusSource,
    manifest: CuratedCorpusManifest,
    transport: UpstreamHttpTransport,
  ): UpstreamFetchResult {
    val validated =
      CuratedCorpusLoader.parseManifest(
        prettyJson.encodeToString(CuratedCorpusManifest.serializer(), manifest),
      )
    val normalizedRoot = outputDir.toAbsolutePath().normalize()
    var fetched = 0
    var cached = 0
    for (entry in validated.entries) {
      val target = resolveSafeChild(normalizedRoot, entry.fileName)
      if (isValidCachedFile(target, entry)) {
        cached++
        continue
      }
      val bytes = transport.downloadFile(source.rawFileUrl(entry.fileName))
      CuratedCorpusLoader.verifyEntryBytes(entry, bytes)
      writeAtomically(target, bytes)
      fetched++
    }
    writeManifest(outputDir, validated)
    return UpstreamFetchResult(outputDir, validated, fetchedCount = fetched, cachedCount = cached)
  }

  private fun fetchDiscoveredCorpus(
    outputDir: Path,
    source: UpstreamCorpusSource,
    transport: UpstreamHttpTransport,
  ): UpstreamFetchResult {
    val existingByFile = loadExistingEntriesForCommit(outputDir, source.commitSha)
    val fileNames = transport.listRcFiles(source).distinct().sorted()
    require(fileNames.isNotEmpty()) {
      "No .rc fixtures discovered at ${source.sourceRepo}/${source.sourcePath}@${source.commitSha}"
    }
    val normalizedRoot = outputDir.toAbsolutePath().normalize()
    val entries = ArrayList<CuratedFixtureEntry>(fileNames.size)
    var fetched = 0
    var cached = 0
    for (fileName in fileNames) {
      val target = resolveSafeChild(normalizedRoot, fileName)
      val existing = existingByFile[fileName]
      if (existing != null && isValidCachedFile(target, existing)) {
        entries.add(existing)
        cached++
        continue
      }
      val bytes = transport.downloadFile(source.rawFileUrl(fileName))
      require(bytes.isNotEmpty()) { "Downloaded empty .rc fixture: $fileName" }
      val entry =
        CuratedFixtureEntry(
          id = fileName.removeSuffix(".rc"),
          fileName = fileName,
          category = DEFAULT_CATEGORY,
          sizeBytes = bytes.size,
          sha256 = CuratedCorpusLoader.sha256Hex(bytes),
        )
      writeAtomically(target, bytes)
      entries.add(entry)
      fetched++
    }
    val manifest =
      CuratedCorpusManifest(
        sourceRepo = source.sourceRepo,
        sourcePath = source.sourcePath,
        commitSha = source.commitSha,
        license = source.license,
        entries = entries,
      )
    val validated =
      CuratedCorpusLoader.parseManifest(
        prettyJson.encodeToString(CuratedCorpusManifest.serializer(), manifest),
      )
    writeManifest(outputDir, validated)
    return UpstreamFetchResult(outputDir, validated, fetchedCount = fetched, cachedCount = cached)
  }

  private fun loadExistingEntriesForCommit(
    outputDir: Path,
    commitSha: String,
  ): Map<String, CuratedFixtureEntry> {
    val manifestPath = outputDir.resolve(CuratedCorpusLoader.MANIFEST_FILE_NAME)
    if (!Files.isRegularFile(manifestPath)) return emptyMap()
    val parsed =
      runCatching { CuratedCorpusLoader.parseManifest(Files.readString(manifestPath)) }.getOrNull()
        ?: return emptyMap()
    return if (parsed.commitSha == commitSha) parsed.entries.associateBy { it.fileName }
    else emptyMap()
  }

  private fun writeManifest(outputDir: Path, manifest: CuratedCorpusManifest) {
    val raw = prettyJson.encodeToString(CuratedCorpusManifest.serializer(), manifest) + "\n"
    writeAtomically(
      outputDir.resolve(CuratedCorpusLoader.MANIFEST_FILE_NAME),
      raw.toByteArray(Charsets.UTF_8),
    )
  }
}

private fun isValidCachedFile(path: Path, entry: CuratedFixtureEntry): Boolean {
  if (!Files.isRegularFile(path)) return false
  val bytes = Files.readAllBytes(path)
  return bytes.size == entry.sizeBytes && CuratedCorpusLoader.sha256Hex(bytes) == entry.sha256
}

private fun writeAtomically(target: Path, bytes: ByteArray) {
  val temp = Files.createTempFile(target.parent, ".tmp-", ".rc")
  try {
    Files.write(temp, bytes)
    try {
      Files.move(
        temp,
        target,
        StandardCopyOption.REPLACE_EXISTING,
        StandardCopyOption.ATOMIC_MOVE,
      )
    } catch (_: AtomicMoveNotSupportedException) {
      Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
    }
  } finally {
    Files.deleteIfExists(temp)
  }
}

private fun resolveSafeChild(normalizedRoot: Path, fileName: String): Path {
  val resolved = normalizedRoot.resolve(fileName).normalize()
  require(resolved.parent == normalizedRoot) {
    "Fixture path '$fileName' escapes corpus directory $normalizedRoot"
  }
  return resolved
}

/** CLI entrypoint for the `:rcli-conformance:fetchUpstreamCorpus` Gradle task. */
fun main(args: Array<String>) {
  require(args.isNotEmpty()) { "Usage: UpstreamCorpusFetcherKt <outputDir> [commitSha]" }
  val outputDir = Path.of(args[0])
  val commitSha =
    args.getOrNull(1)?.takeIf { it.isNotBlank() } ?: UpstreamCorpusSource.DEFAULT_COMMIT_SHA
  val source = UpstreamCorpusSource(commitSha = commitSha)
  val result = UpstreamCorpusFetcher.fetch(outputDir = outputDir, source = source)
  println(
    "Upstream corpus ready at ${result.outputDir}: " +
      "${result.manifest.entries.size} fixtures " +
      "(fetched=${result.fetchedCount}, cached=${result.cachedCount}, commit=${source.commitSha}).",
  )
}
