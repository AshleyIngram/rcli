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
    val baseProfiles = baseline?.profiles?.associateBy { it.profileId }.orEmpty()
    val baseTiers = baseline?.tiers?.associateBy { it.tierId }.orEmpty()

    val profileDeltas =
      current.profiles.map { cur ->
        val prev = baseProfiles[cur.profileId]
        val prevOps = prev?.opcodes?.associateBy { it.id }.orEmpty()
        val newlySupported = mutableListOf<String>()
        val newlyRegressed = mutableListOf<String>()

        if (prev != null) {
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
        }

        ProfileDelta(
          profileId = cur.profileId,
          supportedDelta = cur.supportedCount - (prev?.supportedCount ?: 0),
          approximatedDelta = cur.approximatedCount - (prev?.approximatedCount ?: 0),
          unsupportedDelta = cur.unsupportedCount - (prev?.unsupportedCount ?: 0),
          newlySupported = newlySupported,
          newlyRegressed = newlyRegressed,
        )
      }

    val tierDeltas =
      current.tiers.map { cur ->
        val prev = baseTiers[cur.tierId]
        TierDelta(
          tierId = cur.tierId,
          name = cur.name,
          passedDelta = cur.passed - (prev?.passed ?: 0),
          totalDelta = cur.total - (prev?.total ?: 0),
          currentPassed = cur.passed,
          currentTotal = cur.total,
        )
      }

    val hasRegressions =
      baseline != null &&
        (profileDeltas.any { it.newlyRegressed.isNotEmpty() } ||
          tierDeltas.any { it.passedDelta < 0 })

    return ConformanceDelta(
      hasBaseline = baseline != null,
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
    appendLine()
    appendLine("### Profile Opcode Coverage (${current.totalSchemaOpcodes} upstream opcodes)")
    appendLine()
    appendLine("| Profile | Supported | Approximated | Unsupported |")
    appendLine("| :--- | ---: | ---: | ---: |")
    for (p in current.profiles) {
      val d = delta.profileDeltas.first { it.profileId == p.profileId }
      val sup = formatDelta(d.supportedDelta, delta.hasBaseline)
      val approx = formatDelta(d.approximatedDelta, delta.hasBaseline)
      val unsup = formatDelta(d.unsupportedDelta, delta.hasBaseline)
      appendLine(
        "| `${p.profileId}` | ${p.supportedCount} ($sup) | " +
          "${p.approximatedCount} ($approx) | ${p.unsupportedCount} ($unsup) |",
      )
    }
    appendLine()
    appendLine("### Conformance Tiers")
    appendLine()
    appendLine("| Tier | Name | Passed / Total | Delta |")
    appendLine("| :--- | :--- | ---: | ---: |")
    for (t in delta.tierDeltas) {
      appendLine(
        "| ${t.tierId} | ${t.name} | ${t.currentPassed} / ${t.currentTotal} | " +
          "${formatDelta(t.passedDelta, delta.hasBaseline)} |",
      )
    }

    val improvements =
      delta.profileDeltas.flatMap { pd ->
        pd.newlySupported.map { "`${pd.profileId}`: $it" }
      }
    val regressions =
      delta.profileDeltas.flatMap { pd ->
        pd.newlyRegressed.map { "`${pd.profileId}`: $it" }
      }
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
}
