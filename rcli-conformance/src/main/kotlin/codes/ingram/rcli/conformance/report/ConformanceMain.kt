package codes.ingram.rcli.conformance.report

import codes.ingram.rcli.conformance.corpus.CuratedCorpusLoader
import codes.ingram.rcli.conformance.corpus.UpstreamCorpusFetcher
import java.nio.file.Files
import java.nio.file.Path

/** CLI entrypoint invoked by Gradle conformance reporting, diffing, gallery, and site tasks. */
fun main(args: Array<String>) {
  require(args.isNotEmpty()) {
    "Expected command: report <outDir> [gitSha] | " +
      "diff <baselineJson> <currentJson> <outMd> | site <outDir> [gitSha] | " +
      "gallery <outDir> [fullCorpus] [upstreamCorpusDir] [dashboardHref] | demos <outDir>"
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
    "gallery" -> runGalleryCommand(args)
    "demos" -> {
      require(args.size >= 2) { "Usage: demos <outDir>" }
      DemoPreviewGallery.writeAll(Path.of(args[1]))
    }
    else -> throw IllegalArgumentException("Unknown conformance command: $cmd")
  }
}

private fun runGalleryCommand(args: Array<String>) {
  require(args.size >= 2) {
    "Usage: gallery <outDir> [fullCorpus] [upstreamCorpusDir] [dashboardHref]"
  }
  val outDir = Path.of(args[1])
  val fullCorpus = args.getOrNull(2).equals("true", ignoreCase = true)
  val fixtures =
    if (fullCorpus) {
      val upstreamDir =
        args.getOrNull(3)?.takeIf { it.isNotBlank() }?.let(Path::of)
          ?: UpstreamCorpusFetcher.configuredCorpusDir()
          ?: Path.of("build/upstream-corpus")
      UpstreamCorpusFetcher.loadOptionalUpstreamCorpus(corpusDir = upstreamDir, enabled = true)
    } else {
      CuratedCorpusLoader.loadAll()
    }
  val dashboardHref = args.getOrNull(4)?.takeIf { it.isNotBlank() }
  val corpusLabel = if (fullCorpus) "upstream" else "curated"
  val result =
    CorpusGalleryGenerator.generate(
      fixtures = fixtures,
      outputDir = outDir,
      corpusLabel = corpusLabel,
      config = CorpusGalleryConfig(dashboardHref = dashboardHref),
    )
  println(
    "Corpus visual gallery ($corpusLabel) generated at ${outDir.resolve("index.html")}: " +
      "${result.passedCount}/${result.totalCount} passed (failed=${result.failedCount}).",
  )
}
