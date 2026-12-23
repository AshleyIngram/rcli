package codes.ingram.rcli.conformance.corpus

import java.util.Collections

/**
 * Unified public catalog of all deterministic synthetic RemoteCompose conformance fixtures and
 * their symmetric positive / negative-control pairs.
 */
object SyntheticFixtureCatalog {
  /** All synthetic fixtures in deterministic registration order (unmodifiable). */
  val all: List<SyntheticFixture> =
    Collections.unmodifiableList(
      LayoutSyntheticFixtures.all + ExpressionAndStateFixtures.all + CanvasAndThemeFixtures.all,
    )

  private val byIdMap: Map<String, SyntheticFixture> = all.associateBy { it.id }

  private val byCategoryMap: Map<FixtureCategory, List<SyntheticFixture>> =
    all.groupBy { it.category }.mapValues { (_, list) -> Collections.unmodifiableList(list) }

  private val orderedPairs: List<Pair<SyntheticFixture, SyntheticFixture>> =
    Collections.unmodifiableList(
      all
        .filter { it.polarity == FixturePolarity.POSITIVE }
        .map { positive ->
          val controlId =
            requireNotNull(positive.pairedControlId) {
              "Positive fixture '${positive.id}' is missing pairedControlId"
            }
          positive to byId(controlId)
        },
    )

  /** Looks up a fixture by [id], throwing [IllegalArgumentException] if absent. */
  fun byId(id: String): SyntheticFixture =
    requireNotNull(byIdMap[id]) { "Unknown synthetic fixture: $id" }

  /** Returns all fixtures matching [category] in deterministic catalog order. */
  fun byCategory(category: FixtureCategory): List<SyntheticFixture> =
    byCategoryMap[category].orEmpty()

  /** Returns each `(positive, negativeControl)` pair in deterministic catalog order. */
  fun pairs(): List<Pair<SyntheticFixture, SyntheticFixture>> = orderedPairs
}
