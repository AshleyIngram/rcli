package codes.ingram.rcli.conformance.corpus

import java.security.MessageDigest
import java.util.Collections
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Provenance and integrity manifest describing a pinned set of upstream RemoteCompose `.rc`
 * conformance fixtures bundled on the classpath.
 */
@Serializable
data class CuratedCorpusManifest(
  val sourceRepo: String,
  val sourcePath: String,
  val commitSha: String,
  val license: String,
  val entries: List<CuratedFixtureEntry>,
)

/** Metadata and expected SHA-256 digest for a single curated `.rc` fixture file. */
@Serializable
data class CuratedFixtureEntry(
  val id: String,
  val fileName: String,
  val category: String,
  val sizeBytes: Int,
  val sha256: String,
)

/**
 * Integrity-verified curated upstream `.rc` fixture with immutable wire bytes.
 *
 * Both construction and [bytes] defensively copy the backing array so callers cannot mutate the
 * verified payload in place.
 */
class CuratedFixture(val entry: CuratedFixtureEntry, bytes: ByteArray) {
  private val rawBytes: ByteArray = bytes.copyOf()

  val id: String
    get() = entry.id

  val fileName: String
    get() = entry.fileName

  val category: String
    get() = entry.category

  val sha256: String
    get() = entry.sha256

  val sizeBytes: Int
    get() = entry.sizeBytes

  init {
    CuratedCorpusLoader.verifyEntryBytes(entry, rawBytes)
  }

  /** Returns a defensive copy of the verified `.rc` wire payload. */
  fun bytes(): ByteArray = rawBytes.copyOf()

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other !is CuratedFixture) return false
    return entry == other.entry && rawBytes.contentEquals(other.rawBytes)
  }

  override fun hashCode(): Int = 31 * entry.hashCode() + rawBytes.contentHashCode()

  override fun toString(): String =
    "CuratedFixture(id='$id', fileName='$fileName', category='$category', " +
      "sizeBytes=$sizeBytes, sha256='$sha256')"
}

/**
 * Loads and integrity-checks the curated upstream AndroidX RemoteCompose `.rc` corpus bundled under
 * [DEFAULT_RESOURCE_ROOT].
 */
object CuratedCorpusLoader {
  const val DEFAULT_RESOURCE_ROOT: String = "corpus/curated"
  const val MANIFEST_FILE_NAME: String = "MANIFEST.json"
  const val NOTICE_FILE_NAME: String = "NOTICE.txt"

  private const val HEX_DIGITS: String = "0123456789abcdef"
  private const val RC_EXTENSION: String = ".rc"

  private val COMMIT_SHA_REGEX: Regex = Regex("^[0-9a-f]{40}$")
  private val SHA256_HEX_REGEX: Regex = Regex("^[0-9a-f]{64}$")
  private val SAFE_FILE_NAME_REGEX: Regex = Regex("^[A-Za-z0-9][A-Za-z0-9._-]*\\.rc$")
  private val json: Json = Json { ignoreUnknownKeys = false }

  /**
   * Parses raw `MANIFEST.json` text and strictly validates provenance metadata, safe relative
   * filenames, uniqueness of IDs/filenames, positive byte lengths, and SHA-256 hex formatting.
   */
  fun parseManifest(rawJson: String): CuratedCorpusManifest {
    val parsed = json.decodeFromString(CuratedCorpusManifest.serializer(), rawJson)
    require(parsed.sourceRepo.isNotBlank()) { "Manifest sourceRepo must not be blank" }
    require(parsed.sourcePath.isNotBlank()) { "Manifest sourcePath must not be blank" }
    require(parsed.license.isNotBlank()) { "Manifest license must not be blank" }
    require(COMMIT_SHA_REGEX.matches(parsed.commitSha)) {
      "Manifest commitSha must be 40 lowercase hex characters, was '${parsed.commitSha}'"
    }
    require(parsed.entries.isNotEmpty()) { "Manifest entries must not be empty" }

    val seenIds = HashSet<String>(parsed.entries.size)
    val seenFileNames = HashSet<String>(parsed.entries.size)
    for (entry in parsed.entries) {
      validateEntry(entry)
      require(seenIds.add(entry.id)) { "Duplicate fixture id in manifest: '${entry.id}'" }
      require(seenFileNames.add(entry.fileName)) {
        "Duplicate fixture fileName in manifest: '${entry.fileName}'"
      }
    }

    return parsed.copy(entries = Collections.unmodifiableList(parsed.entries.toList()))
  }

  /** Loads and validates [MANIFEST_FILE_NAME] from [resourceRoot] on [classLoader]. */
  fun loadManifest(
    classLoader: ClassLoader = CuratedCorpusLoader::class.java.classLoader,
    resourceRoot: String = DEFAULT_RESOURCE_ROOT,
  ): CuratedCorpusManifest {
    val normalizedRoot = normalizeResourceRoot(resourceRoot)
    val manifestPath = "$normalizedRoot/$MANIFEST_FILE_NAME"
    val rawJson = readResourceBytes(classLoader, manifestPath).toString(Charsets.UTF_8)
    return parseManifest(rawJson)
  }

  /**
   * Loads every fixture listed in [MANIFEST_FILE_NAME] from [resourceRoot], verifying presence,
   * exact byte length, and SHA-256 digest for each file.
   */
  fun loadAll(
    classLoader: ClassLoader = CuratedCorpusLoader::class.java.classLoader,
    resourceRoot: String = DEFAULT_RESOURCE_ROOT,
  ): List<CuratedFixture> {
    val normalizedRoot = normalizeResourceRoot(resourceRoot)
    val manifest = loadManifest(classLoader, normalizedRoot)
    val fixtures = manifest.entries.map { entry -> loadEntry(entry, classLoader, normalizedRoot) }
    return Collections.unmodifiableList(fixtures)
  }

  /**
   * Loads and verifies the single curated fixture identified by [id], throwing
   * [IllegalArgumentException] if [id] is blank or absent from the manifest.
   */
  fun loadById(
    id: String,
    classLoader: ClassLoader = CuratedCorpusLoader::class.java.classLoader,
    resourceRoot: String = DEFAULT_RESOURCE_ROOT,
  ): CuratedFixture {
    require(id.isNotBlank()) { "Fixture id must not be blank" }
    val normalizedRoot = normalizeResourceRoot(resourceRoot)
    val manifest = loadManifest(classLoader, normalizedRoot)
    val entry =
      requireNotNull(manifest.entries.firstOrNull { it.id == id }) {
        "Unknown curated fixture id: '$id'"
      }
    return loadEntry(entry, classLoader, normalizedRoot)
  }

  /**
   * Verifies that [bytes] matches both [CuratedFixtureEntry.sizeBytes] and
   * [CuratedFixtureEntry.sha256], throwing [IllegalStateException] on any discrepancy.
   */
  fun verifyEntryBytes(entry: CuratedFixtureEntry, bytes: ByteArray) {
    check(bytes.size == entry.sizeBytes) {
      "Size mismatch for curated fixture '${entry.id}' (${entry.fileName}): " +
        "expected ${entry.sizeBytes} bytes, got ${bytes.size} bytes"
    }
    val actualSha256 = sha256Hex(bytes)
    check(actualSha256 == entry.sha256) {
      "SHA-256 mismatch for curated fixture '${entry.id}' (${entry.fileName}): " +
        "expected ${entry.sha256}, got $actualSha256"
    }
  }

  /** Computes the lowercase 64-character hexadecimal SHA-256 digest of [bytes]. */
  fun sha256Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    val chars = CharArray(digest.size * 2)
    for (index in digest.indices) {
      val value = digest[index].toInt() and 0xFF
      chars[index * 2] = HEX_DIGITS[value ushr 4]
      chars[index * 2 + 1] = HEX_DIGITS[value and 0x0F]
    }
    return String(chars)
  }

  private fun validateEntry(entry: CuratedFixtureEntry) {
    require(entry.id.isNotBlank() && entry.id == entry.id.trim()) {
      "Fixture id must be non-blank without surrounding whitespace, was '${entry.id}'"
    }
    require(entry.category.isNotBlank() && entry.category == entry.category.trim()) {
      "Fixture '${entry.id}' category must be non-blank without surrounding whitespace"
    }
    val fileName = entry.fileName
    require(
      fileName.endsWith(RC_EXTENSION) &&
        !fileName.contains('/') &&
        !fileName.contains('\\') &&
        !fileName.contains("..") &&
        SAFE_FILE_NAME_REGEX.matches(fileName),
    ) {
      "Fixture '${entry.id}' fileName must be a safe relative .rc filename, was '$fileName'"
    }
    require(entry.sizeBytes > 0) {
      "Fixture '${entry.id}' sizeBytes must be positive, was ${entry.sizeBytes}"
    }
    require(SHA256_HEX_REGEX.matches(entry.sha256)) {
      "Fixture '${entry.id}' sha256 must be 64 lowercase hex characters, was '${entry.sha256}'"
    }
  }

  private fun loadEntry(
    entry: CuratedFixtureEntry,
    classLoader: ClassLoader,
    normalizedRoot: String,
  ): CuratedFixture {
    val resourcePath = "$normalizedRoot/${entry.fileName}"
    val bytes = readResourceBytes(classLoader, resourcePath)
    return CuratedFixture(entry, bytes)
  }

  private fun readResourceBytes(classLoader: ClassLoader, resourcePath: String): ByteArray {
    val stream =
      checkNotNull(classLoader.getResourceAsStream(resourcePath)) {
        "Missing curated corpus resource on classpath: $resourcePath"
      }
    return stream.use { it.readBytes() }
  }

  private fun normalizeResourceRoot(resourceRoot: String): String {
    val trimmed = resourceRoot.trim('/')
    require(trimmed.isNotBlank()) { "resourceRoot must not be blank" }
    val segments = trimmed.split('/')
    require(
      !trimmed.contains('\\') &&
        segments.none { it.isBlank() || it != it.trim() || it == "." || it == ".." },
    ) {
      "resourceRoot must be a clean relative resource path, was '$resourceRoot'"
    }
    return trimmed
  }
}
