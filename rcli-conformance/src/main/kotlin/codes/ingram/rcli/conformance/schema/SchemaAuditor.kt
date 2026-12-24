package codes.ingram.rcli.conformance.schema

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.Operations
import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.core.profile.SupportLevel
import codes.ingram.rcli.core.profile.TerminalProfile
import java.util.Collections

/**
 * Result of a Tier 0 schema & runtime opcode coverage audit for a [TerminalProfile].
 *
 * Verifies that:
 * 1. The bundled `schema/operations.json` API level matches the active `remote-core` API level.
 * 2. Every opcode declared in `schema/operations.json` is registered in `remote-core`.
 * 3. Every schema opcode and every runtime opcode in `Operations.getAllKnownOperations(apiLevel)`
 *    has an explicit classification in the audited map with no stale/unknown opcode IDs.
 * 4. [TerminalProfile.opcodeSupport] agrees with every entry in the classified map.
 */
data class SchemaAuditResult(
  val profileId: String,
  val schemaVersion: String,
  val schemaApiLevel: Int,
  val runtimeApiLevel: Int,
  val schemaOpcodeCount: Int,
  val runtimeOpcodeCount: Int,
  val classifiedOpcodeCount: Int,
  val missingFromRuntime: List<Int>,
  val missingSchemaOpcodes: List<Int>,
  val missingRuntimeOpcodes: List<Int>,
  val staleClassifiedOpcodes: List<Int>,
  val mismatchedSupportOpcodes: List<Int>,
  val countsBySupportLevel: Map<SupportLevel, Int>,
  val schemaCountsBySupportLevel: Map<SupportLevel, Int>,
) {
  /** `true` if and only if every Tier 0 API-level, coverage, and consistency invariant passed. */
  val passed: Boolean
    get() =
      schemaApiLevel == runtimeApiLevel &&
        missingFromRuntime.isEmpty() &&
        missingSchemaOpcodes.isEmpty() &&
        missingRuntimeOpcodes.isEmpty() &&
        staleClassifiedOpcodes.isEmpty() &&
        mismatchedSupportOpcodes.isEmpty()

  /** Formats a deterministic single-paragraph diagnostic summary of this audit result. */
  fun formatSummary(): String = buildString {
    val status = if (passed) "PASS" else "FAIL"
    append("Tier 0 Schema Audit [$status] profile='$profileId' ")
    append("schema=$schemaVersion (api=$schemaApiLevel, ops=$schemaOpcodeCount) ")
    append("runtime=(api=$runtimeApiLevel, ops=$runtimeOpcodeCount) ")
    append("classified=$classifiedOpcodeCount ")
    append("runtimeCounts=(${formatSupportCounts(countsBySupportLevel)}) ")
    append("schemaCounts=(${formatSupportCounts(schemaCountsBySupportLevel)})")
    for (diagnostic in failureDiagnostics()) {
      append(" | ").append(diagnostic)
    }
  }

  private fun failureDiagnostics(): List<String> = buildList {
    if (schemaApiLevel != runtimeApiLevel) {
      add("apiLevelMismatch(schema=$schemaApiLevel, runtime=$runtimeApiLevel)")
    }
    listOf(
        "missingFromRuntime" to missingFromRuntime,
        "missingSchemaOpcodes" to missingSchemaOpcodes,
        "missingRuntimeOpcodes" to missingRuntimeOpcodes,
        "staleClassifiedOpcodes" to staleClassifiedOpcodes,
        "mismatchedSupportOpcodes" to mismatchedSupportOpcodes,
      )
      .forEach { (label, ids) -> if (ids.isNotEmpty()) add("$label=$ids") }
  }
}

private fun formatSupportCounts(counts: Map<SupportLevel, Int>): String =
  SupportLevel.entries.joinToString("/") { level -> (counts[level] ?: 0).toString() }

/**
 * Tier 0 schema coverage auditor validating [TerminalProfile] opcode classifications against both
 * `schema/operations.json` (`remote-generator`) and `Operations.getAllKnownOperations(apiLevel)`
 * (`remote-core`).
 */
object SchemaAuditor {
  /**
   * Returns all known runtime wire opcodes registered in `remote-core` for [apiLevel].
   *
   * Uses `Operations.getAllKnownOperations(apiLevel)` rather than `Operations.getOperations(...)`
   * because the multi-profile overload intersects profile bitmasks and silently drops opcodes.
   */
  fun loadKnownRuntimeOpcodes(apiLevel: Int = CoreDocument.getDocumentApiLevel()): Set<Int> {
    require(apiLevel > 0) { "apiLevel must be > 0, was $apiLevel" }
    val known =
      checkNotNull(Operations.getAllKnownOperations(apiLevel)) {
        "Operations.getAllKnownOperations($apiLevel) returned null"
      }
    return Collections.unmodifiableSet(LinkedHashSet(known.keySet().sorted()))
  }

  /** Audits [StandardTerminalProfile] against [schema] and [knownRuntimeOpcodes]. */
  fun audit(
    profile: StandardTerminalProfile,
    schema: OperationsSchema = OperationsSchemaLoader.load(),
    runtimeApiLevel: Int = CoreDocument.getDocumentApiLevel(),
    knownRuntimeOpcodes: Set<Int> = loadKnownRuntimeOpcodes(runtimeApiLevel),
  ): SchemaAuditResult =
    audit(
      profile = profile,
      classifiedOpcodes = profile.classifiedOpcodes,
      schema = schema,
      runtimeApiLevel = runtimeApiLevel,
      knownRuntimeOpcodes = knownRuntimeOpcodes,
    )

  /** Audits any [TerminalProfile] and its explicit [classifiedOpcodes] map. */
  fun audit(
    profile: TerminalProfile,
    classifiedOpcodes: Map<Int, SupportLevel>,
    schema: OperationsSchema = OperationsSchemaLoader.load(),
    runtimeApiLevel: Int = CoreDocument.getDocumentApiLevel(),
    knownRuntimeOpcodes: Set<Int> = loadKnownRuntimeOpcodes(runtimeApiLevel),
  ): SchemaAuditResult {
    require(runtimeApiLevel > 0) { "runtimeApiLevel must be > 0, was $runtimeApiLevel" }
    val schemaIds = schema.operations.map { it.id }.toSet()
    val classifiedIds = classifiedOpcodes.keys

    val missingFromRuntime = (schemaIds - knownRuntimeOpcodes).sorted()
    val missingSchemaOpcodes = (schemaIds - classifiedIds).sorted()
    val missingRuntimeOpcodes = (knownRuntimeOpcodes - classifiedIds).sorted()
    val staleClassifiedOpcodes = (classifiedIds - knownRuntimeOpcodes).sorted()
    val mismatchedSupportOpcodes =
      classifiedOpcodes.entries
        .filter { (opcode, level) -> profile.opcodeSupport(opcode) != level }
        .map { it.key }
        .sorted()

    return SchemaAuditResult(
      profileId = profile.id,
      schemaVersion = schema.schemaVersion,
      schemaApiLevel = schema.targetApiLevel,
      runtimeApiLevel = runtimeApiLevel,
      schemaOpcodeCount = schemaIds.size,
      runtimeOpcodeCount = knownRuntimeOpcodes.size,
      classifiedOpcodeCount = classifiedOpcodes.size,
      missingFromRuntime = Collections.unmodifiableList(missingFromRuntime),
      missingSchemaOpcodes = Collections.unmodifiableList(missingSchemaOpcodes),
      missingRuntimeOpcodes = Collections.unmodifiableList(missingRuntimeOpcodes),
      staleClassifiedOpcodes = Collections.unmodifiableList(staleClassifiedOpcodes),
      mismatchedSupportOpcodes = Collections.unmodifiableList(mismatchedSupportOpcodes),
      countsBySupportLevel = countByLevel(knownRuntimeOpcodes, classifiedOpcodes),
      schemaCountsBySupportLevel = countByLevel(schemaIds, classifiedOpcodes),
    )
  }

  private fun countByLevel(
    targetOpcodes: Set<Int>,
    classifiedOpcodes: Map<Int, SupportLevel>,
  ): Map<SupportLevel, Int> {
    val counts = LinkedHashMap<SupportLevel, Int>(SupportLevel.entries.size)
    for (level in SupportLevel.entries) {
      counts[level] = 0
    }
    for (opcode in targetOpcodes) {
      val level = classifiedOpcodes[opcode] ?: continue
      counts[level] = counts.getValue(level) + 1
    }
    return Collections.unmodifiableMap(counts)
  }
}
