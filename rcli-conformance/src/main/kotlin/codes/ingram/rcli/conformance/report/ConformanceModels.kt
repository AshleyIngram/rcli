package codes.ingram.rcli.conformance.report

import codes.ingram.rcli.core.profile.SupportLevel
import kotlinx.serialization.Serializable

/** Top-level machine-readable conformance report serialized to `conformance-report.json`. */
@Serializable
data class ConformanceReport(
  val schemaVersion: String,
  val remoteComposeApiLevel: Int,
  val remoteComposeArtifactVersion: String,
  val gitSha: String,
  val generatedAtIso: String,
  val totalSchemaOpcodes: Int,
  val profiles: List<ProfileConformanceSummary>,
  val tiers: List<TierSummary>,
)

/** Per-profile opcode coverage summary (e.g. `standard` and `kitty`). */
@Serializable
data class ProfileConformanceSummary(
  val profileId: String,
  val supportedCount: Int,
  val approximatedCount: Int,
  val unsupportedCount: Int,
  val opcodes: List<OpcodeStatusEntry>,
)

/** Per-opcode classification entry for a terminal profile. */
@Serializable
data class OpcodeStatusEntry(
  val id: Int,
  val name: String,
  val category: String,
  val upstreamProfiles: List<String>,
  val supportLevel: SupportLevel,
)

/** Pass/total metrics for one conformance verification tier (Tiers 0..4). */
@Serializable
data class TierSummary(
  val tierId: String,
  val name: String,
  val passed: Int,
  val total: Int,
  val status: String,
)

/** Computed diff between a baseline report on `main` and a PR's candidate report. */
data class ConformanceDelta(
  val hasBaseline: Boolean,
  val baselineSha: String?,
  val currentSha: String,
  val profileDeltas: List<ProfileDelta>,
  val tierDeltas: List<TierDelta>,
  val hasRegressions: Boolean,
)

/** Delta in supported/approximated/unsupported opcode counts for one profile. */
data class ProfileDelta(
  val profileId: String,
  val currentSupported: Int,
  val currentApproximated: Int,
  val currentUnsupported: Int,
  val supportedDelta: Int,
  val approximatedDelta: Int,
  val unsupportedDelta: Int,
  val newlySupported: List<String>,
  val newlyRegressed: List<String>,
  val added: Boolean = false,
  val removed: Boolean = false,
)

/** Delta in passed/total/failed counts for one conformance tier. */
data class TierDelta(
  val tierId: String,
  val name: String,
  val passedDelta: Int,
  val totalDelta: Int,
  val failedDelta: Int,
  val currentPassed: Int,
  val currentTotal: Int,
  val added: Boolean = false,
  val removed: Boolean = false,
)
