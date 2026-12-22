package dev.rcli.conformance.report

import dev.rcli.core.profile.SupportLevel
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json

/** Computes structured diffs between a baseline `main` [ConformanceReport] and a PR report. */
object ConformanceDiffTool {
  private val json = Json { ignoreUnknownKeys = true }

  /** Loads a [ConformanceReport] from [path], returning `null` if the file does not exist. */
  fun readReportOrNull(path: Path?): ConformanceReport? {
    if (path == null || !Files.isRegularFile(path)) return null
    val raw = Files.readString(path)
    return json.decodeFromString(ConformanceReport.serializer(), raw)
  }

  /** Computes the [ConformanceDelta] from [baseline] (nullable for first run) to [current]. */
  fun diff(baseline: ConformanceReport?, current: ConformanceReport): ConformanceDelta {
    val hasBaseline = baseline != null
    val baseProfiles = baseline?.profiles?.associateBy { it.profileId }.orEmpty()
    val curProfiles = current.profiles.associateBy { it.profileId }
    val allProfileIds = buildList {
      current.profiles.forEach { add(it.profileId) }
      baseline?.profiles?.forEach { if (it.profileId !in curProfiles) add(it.profileId) }
    }
    val profileDeltas = allProfileIds.map { id ->
      diffProfile(id, baseProfiles[id], curProfiles[id], hasBaseline)
    }

    val baseTiers = baseline?.tiers?.associateBy { it.tierId }.orEmpty()
    val curTiers = current.tiers.associateBy { it.tierId }
    val allTierIds = buildList {
      current.tiers.forEach { add(it.tierId) }
      baseline?.tiers?.forEach { if (it.tierId !in curTiers) add(it.tierId) }
    }
    val tierDeltas = allTierIds.map { id -> diffTier(id, baseTiers[id], curTiers[id], hasBaseline) }

    val hasRegressions =
      hasBaseline &&
        (profileDeltas.any { it.removed || it.newlyRegressed.isNotEmpty() } ||
          tierDeltas.any { it.removed || it.passedDelta < 0 || it.failedDelta > 0 })

    return ConformanceDelta(
      hasBaseline = hasBaseline,
      baselineSha = baseline?.gitSha,
      currentSha = current.gitSha,
      profileDeltas = profileDeltas,
      tierDeltas = tierDeltas,
      hasRegressions = hasRegressions,
    )
  }

  /** Renders [delta] as a concise Markdown block suitable for sticky GitHub PR comments. */
  fun renderMarkdown(delta: ConformanceDelta, current: ConformanceReport): String = buildString {
    appendLine("<!-- rcli-conformance-report -->")
    appendLine("## `rcli` Conformance Report")
    appendLine()
    if (delta.hasBaseline) {
      appendLine("Comparing `${delta.currentSha}` against baseline `${delta.baselineSha}`.")
    } else {
      appendLine(
        "No `main` baseline report published yet — showing snapshot for `${delta.currentSha}`.",
      )
    }
    if (delta.hasRegressions) {
      appendLine()
      appendLine("> [!WARNING]")
      appendLine("> Conformance regressions detected in this PR. Please explain or resolve them.")
    }
    appendProfileTable(delta, current.totalSchemaOpcodes)
    appendTierTable(delta)
    appendOpcodeChanges(delta)
  }

  private fun diffProfile(
    profileId: String,
    prev: ProfileConformanceSummary?,
    cur: ProfileConformanceSummary?,
    hasBaseline: Boolean,
  ): ProfileDelta {
    if (!hasBaseline) {
      val currentProfile = checkNotNull(cur)
      return ProfileDelta(
        profileId = profileId,
        currentSupported = currentProfile.supportedCount,
        currentApproximated = currentProfile.approximatedCount,
        currentUnsupported = currentProfile.unsupportedCount,
        supportedDelta = 0,
        approximatedDelta = 0,
        unsupportedDelta = 0,
        newlySupported = emptyList(),
        newlyRegressed = emptyList(),
      )
    }
    val (newlySupported, newlyRegressed) = diffOpcodeStatuses(prev, cur)
    val curSup = cur?.supportedCount ?: 0
    val curApprox = cur?.approximatedCount ?: 0
    val curUnsup = cur?.unsupportedCount ?: 0
    return ProfileDelta(
      profileId = profileId,
      currentSupported = curSup,
      currentApproximated = curApprox,
      currentUnsupported = curUnsup,
      supportedDelta = curSup - (prev?.supportedCount ?: 0),
      approximatedDelta = curApprox - (prev?.approximatedCount ?: 0),
      unsupportedDelta = curUnsup - (prev?.unsupportedCount ?: 0),
      newlySupported = newlySupported,
      newlyRegressed = newlyRegressed,
      added = prev == null && cur != null,
      removed = prev != null && cur == null,
    )
  }

  private fun diffOpcodeStatuses(
    prev: ProfileConformanceSummary?,
    cur: ProfileConformanceSummary?,
  ): Pair<List<String>, List<String>> {
    val newlySupported = mutableListOf<String>()
    val newlyRegressed = mutableListOf<String>()
    if (prev != null && cur == null) {
      prev.opcodes
        .filter { it.supportLevel != SupportLevel.UNSUPPORTED }
        .forEach { op ->
          newlyRegressed.add("${op.name} (${op.id}): ${op.supportLevel} -> REMOVED")
        }
      return newlySupported to newlyRegressed
    }
    if (cur == null) return newlySupported to newlyRegressed

    val prevOps = prev?.opcodes?.associateBy { it.id }.orEmpty()
    val curOps = cur.opcodes.associateBy { it.id }
    for (op in cur.opcodes) {
      val prevLevel = prevOps[op.id]?.supportLevel ?: SupportLevel.UNSUPPORTED
      val curRank = supportRank(op.supportLevel)
      val prevRank = supportRank(prevLevel)
      if (curRank > prevRank) {
        newlySupported.add("${op.name} (${op.id}): $prevLevel -> ${op.supportLevel}")
      } else if (curRank < prevRank) {
        newlyRegressed.add("${op.name} (${op.id}): $prevLevel -> ${op.supportLevel}")
      }
    }
    for (prevOp in prev?.opcodes.orEmpty()) {
      if (prevOp.id !in curOps && prevOp.supportLevel != SupportLevel.UNSUPPORTED) {
        newlyRegressed.add("${prevOp.name} (${prevOp.id}): ${prevOp.supportLevel} -> REMOVED")
      }
    }
    return newlySupported to newlyRegressed
  }

  private fun diffTier(
    tierId: String,
    prev: TierSummary?,
    cur: TierSummary?,
    hasBaseline: Boolean,
  ): TierDelta {
    if (!hasBaseline) {
      val currentTier = checkNotNull(cur)
      return TierDelta(
        tierId = tierId,
        name = currentTier.name,
        passedDelta = 0,
        totalDelta = 0,
        failedDelta = 0,
        currentPassed = currentTier.passed,
        currentTotal = currentTier.total,
      )
    }
    val curPassed = cur?.passed ?: 0
    val curTotal = cur?.total ?: 0
    val prevPassed = prev?.passed ?: 0
    val prevTotal = prev?.total ?: 0
    val curFailed = (curTotal - curPassed).coerceAtLeast(0)
    val prevFailed = (prevTotal - prevPassed).coerceAtLeast(0)
    return TierDelta(
      tierId = tierId,
      name = cur?.name ?: checkNotNull(prev).name,
      passedDelta = curPassed - prevPassed,
      totalDelta = curTotal - prevTotal,
      failedDelta = curFailed - prevFailed,
      currentPassed = curPassed,
      currentTotal = curTotal,
      added = prev == null && cur != null,
      removed = prev != null && cur == null,
    )
  }
}

private fun StringBuilder.appendProfileTable(delta: ConformanceDelta, totalOpcodes: Int) {
  appendLine()
  appendLine("### Profile Opcode Coverage ($totalOpcodes upstream opcodes)")
  appendLine()
  appendLine("| Profile | Supported | Approximated | Unsupported |")
  appendLine("| :--- | ---: | ---: | ---: |")
  for (d in delta.profileDeltas) {
    val label =
      when {
        d.removed -> "`${d.profileId}` (removed)"
        d.added -> "`${d.profileId}` (new)"
        else -> "`${d.profileId}`"
      }
    val sup = formatDelta(d.supportedDelta, delta.hasBaseline)
    val approx = formatDelta(d.approximatedDelta, delta.hasBaseline)
    val unsup = formatDelta(d.unsupportedDelta, delta.hasBaseline)
    appendLine(
      "| $label | ${d.currentSupported} ($sup) | " +
        "${d.currentApproximated} ($approx) | ${d.currentUnsupported} ($unsup) |",
    )
  }
}

private fun StringBuilder.appendTierTable(delta: ConformanceDelta) {
  appendLine()
  appendLine("### Conformance Tiers")
  appendLine()
  appendLine("| Tier | Name | Passed / Total | Delta |")
  appendLine("| :--- | :--- | ---: | ---: |")
  for (t in delta.tierDeltas) {
    val nameLabel =
      when {
        t.removed -> "${t.name} (removed)"
        t.added -> "${t.name} (new)"
        else -> t.name
      }
    appendLine(
      "| ${t.tierId} | $nameLabel | ${t.currentPassed} / ${t.currentTotal} | " +
        "${formatDelta(t.passedDelta, delta.hasBaseline)} |",
    )
  }
}

private fun StringBuilder.appendOpcodeChanges(delta: ConformanceDelta) {
  val improvements =
    delta.profileDeltas.flatMap { pd -> pd.newlySupported.map { "`${pd.profileId}`: $it" } }
  val regressions =
    delta.profileDeltas.flatMap { pd -> pd.newlyRegressed.map { "`${pd.profileId}`: $it" } }
  if (improvements.isNotEmpty()) {
    appendLine()
    appendLine("### Newly Supported / Improved Opcodes")
    improvements.forEach { appendLine("- $it") }
  }
  if (regressions.isNotEmpty()) {
    appendLine()
    appendLine("### Regressed Opcodes")
    regressions.forEach { appendLine("- $it") }
  }
}

private fun supportRank(level: SupportLevel): Int =
  when (level) {
    SupportLevel.UNSUPPORTED -> 0
    SupportLevel.APPROXIMATED -> 1
    SupportLevel.SUPPORTED -> 2
  }

private fun formatDelta(value: Int, hasBaseline: Boolean): String =
  when {
    !hasBaseline -> "baseline"
    value > 0 -> "+$value"
    else -> value.toString()
  }
