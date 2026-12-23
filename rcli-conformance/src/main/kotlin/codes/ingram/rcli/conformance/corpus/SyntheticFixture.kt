package codes.ingram.rcli.conformance.corpus

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.RcProfiles
import androidx.compose.remote.core.operations.Header
import androidx.compose.remote.creation.RemoteComposeContext
import androidx.compose.remote.creation.RemoteComposeWriter
import androidx.compose.remote.creation.profile.Profile

/** Functional domain covered by a synthetic RemoteCompose conformance fixture. */
enum class FixtureCategory {
  LAYOUT,
  MODIFIER,
  EXPRESSION,
  STATE,
  TEXT,
  CANVAS,
  THEME,
}

/** Whether a fixture exercises a target feature or serves as its paired negative control. */
enum class FixturePolarity {
  POSITIVE,
  NEGATIVE_CONTROL,
}

/** Nominal document viewport size (in px) for a synthetic conformance fixture. */
data class FixtureViewport(
  val width: Int = SyntheticFixtureSupport.DEFAULT_WIDTH,
  val height: Int = SyntheticFixtureSupport.DEFAULT_HEIGHT,
) {
  init {
    require(width > 0) { "width must be positive, was $width" }
    require(height > 0) { "height must be positive, was $height" }
  }
}

/**
 * Immutable descriptor for a programmatically generated RemoteCompose (`.rc`) test fixture.
 *
 * Calling [buildBytes] always returns a freshly constructed, caller-owned [ByteArray].
 */
class SyntheticFixture(
  val id: String,
  val category: FixtureCategory,
  val polarity: FixturePolarity,
  val pairedControlId: String?,
  val description: String,
  val viewport: FixtureViewport = FixtureViewport(),
  private val bytesBuilder: () -> ByteArray,
) {
  val width: Int
    get() = viewport.width

  val height: Int
    get() = viewport.height

  init {
    require(id.isNotBlank()) { "id must not be blank" }
    require(description.isNotBlank()) { "description must not be blank" }
    require(pairedControlId == null || pairedControlId.isNotBlank()) {
      "pairedControlId must be null or non-blank"
    }
    require(pairedControlId != id) { "pairedControlId must differ from id ($id)" }
  }

  /** Builds a deterministic, caller-owned `.rc` wire payload for this fixture. */
  fun buildBytes(): ByteArray = bytesBuilder().copyOf()

  override fun toString(): String =
    "SyntheticFixture(id='$id', category=$category, polarity=$polarity, " +
      "pairedControlId=$pairedControlId, width=$width, height=$height)"
}

internal data class FixtureSpec(
  val id: String,
  val description: String,
  val build: () -> ByteArray,
)

/** Shared JVM document-creation helpers reused across synthetic fixture catalogs. */
internal object SyntheticFixtureSupport {
  const val DEFAULT_WIDTH: Int = 320
  const val DEFAULT_HEIGHT: Int = 240
  const val DEFAULT_MEASURE_VERSION: Int = 4
  const val COMPOSITIONAL_MEASURE_VERSION: Int = 5
  const val DEFAULT_PROFILES: Int = RcProfiles.PROFILE_ANDROIDX or RcProfiles.PROFILE_EXPERIMENTAL
  val DEFAULT_API_LEVEL: Int = CoreDocument.getDocumentApiLevel()

  private val defaultProfile: Profile =
    Profile(DEFAULT_API_LEVEL, DEFAULT_PROFILES, RcPlatformServices.None) { info, profile, cb ->
      RemoteComposeWriter(info, null, profile, cb)
    }

  /**
   * Builds an exact-length `.rc` byte array using [RemoteComposeContext] at [DEFAULT_API_LEVEL].
   */
  fun buildDocument(
    width: Int = DEFAULT_WIDTH,
    height: Int = DEFAULT_HEIGHT,
    contentDescription: String = "synthetic",
    measureVersion: Int = DEFAULT_MEASURE_VERSION,
    block: RemoteComposeContext.() -> Unit,
  ): ByteArray =
    RemoteComposeContext(
        RemoteComposeWriter.HTag(Header.DOC_WIDTH, width),
        RemoteComposeWriter.HTag(Header.DOC_HEIGHT, height),
        RemoteComposeWriter.HTag(Header.DOC_CONTENT_DESCRIPTION, contentDescription),
        RemoteComposeWriter.HTag(Header.FEATURE_MEASURE_VERSION, measureVersion),
        profile = defaultProfile,
        content = block,
      )
      .buffer()

  /** Appends a symmetric positive / negative-control pair to a fixture list. */
  fun MutableList<SyntheticFixture>.addPair(
    category: FixtureCategory,
    viewport: FixtureViewport,
    pos: FixtureSpec,
    neg: FixtureSpec,
  ) {
    add(
      SyntheticFixture(
        pos.id,
        category,
        FixturePolarity.POSITIVE,
        neg.id,
        pos.description,
        viewport,
        pos.build,
      ),
    )
    add(
      SyntheticFixture(
        neg.id,
        category,
        FixturePolarity.NEGATIVE_CONTROL,
        pos.id,
        neg.description,
        viewport,
        neg.build,
      ),
    )
  }
}
