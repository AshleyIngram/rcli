package codes.ingram.rcli.conformance.report

import java.nio.file.Files
import java.nio.file.Path

/** CLI entrypoint invoked by Gradle conformance reporting, diffing, and Pages site tasks. */
fun main(args: Array<String>) {
  require(args.isNotEmpty()) {
    "Expected command: report <outDir> [gitSha] | " +
      "diff <baselineJson> <currentJson> <outMd> | site <outDir> [gitSha]"
  }
  when (val cmd = args[0]) {
    "report" -> {
      require(args.size >= 2) { "Usage: report <outDir> [gitSha]" }
      val outDir = Path.of(args[1])
      val gitSha = args.getOrNull(2)?.takeIf { it.isNotBlank() } ?: "local"
      val report = ConformanceReportGenerator.buildReport(gitSha = gitSha)
      ConformanceReportGenerator.writeReportBundle(report, outDir)
    }
    "diff" -> {
      require(args.size >= 4) { "Usage: diff <baselineJson> <currentJson> <outMd>" }
      val baselinePath = args[1].takeIf { it.isNotBlank() }?.let { Path.of(it) }
      if (baselinePath != null) {
        require(Files.isRegularFile(baselinePath)) {
          "Baseline conformance report not found: $baselinePath"
        }
      }
      val currentPath = Path.of(args[2])
      val outMd = Path.of(args[3])
      val baseline = ConformanceDiffTool.readReportOrNull(baselinePath)
      val current =
        checkNotNull(ConformanceDiffTool.readReportOrNull(currentPath)) {
          "Current conformance report not found at $currentPath"
        }
      val delta = ConformanceDiffTool.diff(baseline, current)
      outMd.parent?.let { Files.createDirectories(it) }
      Files.writeString(outMd, ConformanceDiffTool.renderMarkdown(delta, current))
    }
    "site" -> {
      require(args.size >= 2) { "Usage: site <outDir> [gitSha]" }
      val outDir = Path.of(args[1])
      val gitSha = args.getOrNull(2)?.takeIf { it.isNotBlank() } ?: "local"
      val report = ConformanceReportGenerator.buildReport(gitSha = gitSha)
      ConformanceSiteGenerator.generateSite(report, outDir)
    }
    else -> throw IllegalArgumentException("Unknown conformance command: $cmd")
  }
}
