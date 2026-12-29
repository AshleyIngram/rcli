package codes.ingram.rcli.conformance.report

import codes.ingram.rcli.core.profile.TerminalTheme
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** Single `.rc` document render job executed by a [ReferenceBatchRenderer]. */
class ReferenceRenderJob(
  val id: String,
  rcBytes: ByteArray,
  val outputPng: Path,
  val widthPx: Int,
  val heightPx: Int,
  val theme: TerminalTheme,
  val epochMillis: Long,
) {
  private val rawBytes: ByteArray = rcBytes.copyOf()

  init {
    require(id.isNotBlank() && !id.contains('\t') && !id.contains('\n') && !id.contains('\r')) {
      "Job id must be non-blank without tab/newline characters, was '$id'"
    }
    require(rawBytes.isNotEmpty()) { "Job '$id' rcBytes must not be empty" }
    require(widthPx > 0 && heightPx > 0) {
      "Job '$id' dimensions must be positive, were ${widthPx}x$heightPx"
    }
  }

  /** Returns a defensive copy of the `.rc` payload bytes. */
  fun rcBytes(): ByteArray = rawBytes.copyOf()
}

/** Per-job outcome returned by [ReferenceBatchRenderer.renderBatch]. */
sealed interface ReferenceRenderOutcome {
  /** Reference PNG was written to [ReferenceRenderJob.outputPng]. */
  data object Success : ReferenceRenderOutcome

  /** Reference rendering failed for this fixture with a sanitized diagnostic [message]. */
  data class Failure(val message: String) : ReferenceRenderOutcome
}

/** Batch renderer producing external reference-player PNGs for a corpus of `.rc` documents. */
fun interface ReferenceBatchRenderer {
  /** Renders every job in [jobs] and returns a map from [ReferenceRenderJob.id] to outcome. */
  fun renderBatch(jobs: List<ReferenceRenderJob>): Map<String, ReferenceRenderOutcome>
}

/**
 * Invokes `:rcli-conformance-ref` (`CmpReferencePlayerRendererKt`) in a single isolated JVM
 * subprocess so Compose Multiplatform's Skiko runtime never collides with `:rcli-kitty`.
 */
class SubprocessCmpReferenceRenderer(
  private val classpath: String,
  private val javaExecutable: Path = defaultJavaExecutable(),
  private val timeoutSeconds: Long = DEFAULT_TIMEOUT_SECONDS,
  private val mainClass: String = MAIN_CLASS,
) : ReferenceBatchRenderer {
  init {
    require(classpath.isNotBlank()) { "classpath must not be blank" }
    require(timeoutSeconds > 0L) { "timeoutSeconds must be > 0, was $timeoutSeconds" }
    require(mainClass.isNotBlank()) { "mainClass must not be blank" }
  }

  override fun renderBatch(jobs: List<ReferenceRenderJob>): Map<String, ReferenceRenderOutcome> {
    if (jobs.isEmpty()) return emptyMap()
    val seenIds = HashSet<String>(jobs.size)
    for (job in jobs) {
      require(seenIds.add(job.id)) { "Duplicate ReferenceRenderJob id: '${job.id}'" }
    }
    val workDir = Files.createTempDirectory("rcli-cmp-ref-")
    return try {
      val jobsFile = workDir.resolve("jobs.tsv")
      val resultsFile = workDir.resolve("results.tsv")
      val logFile = workDir.resolve("cmp-ref.log")
      writeManifest(jobs, workDir, jobsFile)

      val process =
        ProcessBuilder(
            javaExecutable.toString(),
            "-Djava.awt.headless=true",
            "-cp",
            classpath,
            mainClass,
            "batch",
            jobsFile.toAbsolutePath().toString(),
            resultsFile.toAbsolutePath().toString(),
          )
          .redirectErrorStream(true)
          .redirectOutput(logFile.toFile())
          .start()

      awaitProcess(process, logFile)
      parseResults(resultsFile, jobs)
    } finally {
      deleteRecursivelyQuietly(workDir)
    }
  }

  private fun writeManifest(jobs: List<ReferenceRenderJob>, workDir: Path, jobsFile: Path) {
    val manifestLines = jobs.mapIndexed { index, job ->
      val rcFile = workDir.resolve("job-$index.rc")
      Files.write(rcFile, job.rcBytes())
      val themeArg = if (job.theme == TerminalTheme.LIGHT) "light" else "dark"
      listOf(
          job.id,
          rcFile.toAbsolutePath().toString(),
          job.outputPng.toAbsolutePath().toString(),
          job.widthPx.toString(),
          job.heightPx.toString(),
          themeArg,
          job.epochMillis.toString(),
          "0.0",
        )
        .joinToString("\t")
    }
    Files.writeString(jobsFile, manifestLines.joinToString("\n", postfix = "\n"), Charsets.UTF_8)
  }

  private fun awaitProcess(process: Process, logFile: Path) {
    val finished =
      try {
        process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
      } catch (interrupted: InterruptedException) {
        process.destroyForcibly()
        process.waitFor(FORCE_KILL_GRACE_SECONDS, TimeUnit.SECONDS)
        Thread.currentThread().interrupt()
        throw IOException("Interrupted while waiting for CMP reference renderer", interrupted)
      }
    val failureMessage =
      when {
        !finished -> {
          process.destroyForcibly()
          process.waitFor(FORCE_KILL_GRACE_SECONDS, TimeUnit.SECONDS)
          "CMP reference renderer timed out after ${timeoutSeconds}s${readLogSnippet(logFile)}"
        }
        process.exitValue() != 0 ->
          "CMP reference renderer exited with code ${process.exitValue()}${readLogSnippet(logFile)}"
        else -> null
      }
    if (failureMessage != null) throw IOException(failureMessage)
  }

  private fun readLogSnippet(logFile: Path): String {
    if (!Files.isRegularFile(logFile)) return ""
    val text = runCatching { Files.readString(logFile, Charsets.UTF_8) }.getOrNull()?.trim()
    return if (text.isNullOrEmpty()) "" else ":\n$text"
  }

  private fun parseResults(
    resultsFile: Path,
    jobs: List<ReferenceRenderJob>,
  ): Map<String, ReferenceRenderOutcome> {
    if (!Files.isRegularFile(resultsFile)) {
      throw IOException("CMP reference renderer did not produce results file: $resultsFile")
    }
    val parsed = LinkedHashMap<String, ReferenceRenderOutcome>(jobs.size)
    Files.readAllLines(resultsFile, Charsets.UTF_8)
      .asSequence()
      .filter { it.isNotBlank() }
      .map { it.split('\t', limit = 3) }
      .filter { it.size >= 2 }
      .forEach { cols ->
        parsed[cols[0]] =
          when (cols[1]) {
            "OK" -> ReferenceRenderOutcome.Success
            else -> ReferenceRenderOutcome.Failure(cols.getOrNull(2) ?: "Reference render failed")
          }
      }
    for (job in jobs) {
      parsed.putIfAbsent(job.id, ReferenceRenderOutcome.Failure("Missing reference result"))
    }
    return parsed
  }

  companion object {
    const val CLASSPATH_PROPERTY: String = "rcli.cmpRefClasspath"
    const val MAIN_CLASS: String = "codes.ingram.rcli.conformance.ref.CmpReferencePlayerRendererKt"
    private const val DEFAULT_TIMEOUT_SECONDS: Long = 300L
    private const val FORCE_KILL_GRACE_SECONDS: Long = 5L

    /** Returns a [SubprocessCmpReferenceRenderer] when `-Drcli.cmpRefClasspath` is configured. */
    fun fromSystemPropertyOrNull(): SubprocessCmpReferenceRenderer? =
      System.getProperty(CLASSPATH_PROPERTY)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.let(::SubprocessCmpReferenceRenderer)

    internal fun defaultJavaExecutable(): Path {
      val javaHome = Path.of(System.getProperty("java.home"))
      val unixBin = javaHome.resolve("bin/java")
      return if (Files.isRegularFile(unixBin)) unixBin else javaHome.resolve("bin/java.exe")
    }
  }
}

private fun deleteRecursivelyQuietly(dir: Path) {
  runCatching {
    Files.walk(dir).use { stream ->
      stream.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
    }
  }
}
