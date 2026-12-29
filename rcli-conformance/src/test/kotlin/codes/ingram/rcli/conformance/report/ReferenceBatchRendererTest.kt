package codes.ingram.rcli.conformance.report

import codes.ingram.rcli.core.profile.TerminalTheme
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ReferenceBatchRendererTest {
  @Test
  fun referenceRenderJob_invalidArgsOrMutatedInput_guardsAndCopiesDefensively(@TempDir tmp: Path) {
    val out = tmp.resolve("a.png")
    assertFailsWith<IllegalArgumentException> {
      ReferenceRenderJob(" ", byteArrayOf(1), out, 10, 10, TerminalTheme.DARK, 0L)
    }
    assertFailsWith<IllegalArgumentException> {
      ReferenceRenderJob("bad\tid", byteArrayOf(1), out, 10, 10, TerminalTheme.DARK, 0L)
    }
    assertFailsWith<IllegalArgumentException> {
      ReferenceRenderJob("empty", ByteArray(0), out, 10, 10, TerminalTheme.DARK, 0L)
    }
    assertFailsWith<IllegalArgumentException> {
      ReferenceRenderJob("zeroW", byteArrayOf(1), out, 0, 10, TerminalTheme.DARK, 0L)
    }

    val original = byteArrayOf(1, 2, 3)
    val job = ReferenceRenderJob("ok", original, out, 10, 10, TerminalTheme.DARK, 0L)
    original[0] = 99
    val copy = job.rcBytes()
    assertThat(copy).isEqualTo(byteArrayOf(1, 2, 3))
    copy[1] = 88
    assertThat(job.rcBytes()).isEqualTo(byteArrayOf(1, 2, 3))
  }

  @Test
  fun renderBatch_emptyJobsInvalidArgsOrDuplicateIds_behavesAsDocumented(@TempDir tmp: Path) {
    assertFailsWith<IllegalArgumentException> { SubprocessCmpReferenceRenderer("  ") }
    assertFailsWith<IllegalArgumentException> {
      SubprocessCmpReferenceRenderer("cp", timeoutSeconds = 0L)
    }

    val renderer = SubprocessCmpReferenceRenderer(classpath = "unused-cp")
    assertThat(renderer.renderBatch(emptyList())).isEmpty()

    val dupA =
      ReferenceRenderJob(
        "dup",
        byteArrayOf(1),
        tmp.resolve("a.png"),
        10,
        10,
        TerminalTheme.DARK,
        0L,
      )
    val dupB =
      ReferenceRenderJob(
        "dup",
        byteArrayOf(2),
        tmp.resolve("b.png"),
        10,
        10,
        TerminalTheme.DARK,
        0L,
      )
    assertFailsWith<IllegalArgumentException> { renderer.renderBatch(listOf(dupA, dupB)) }
  }

  @Test
  fun renderBatch_hangingSubprocess_killsProcessAndThrowsTimeoutIOException(@TempDir tmp: Path) {
    val testClasspath = System.getProperty("java.class.path")
    val renderer =
      SubprocessCmpReferenceRenderer(
        classpath = testClasspath,
        timeoutSeconds = 1L,
        mainClass = HangingChildMain::class.java.name,
      )
    val job =
      ReferenceRenderJob(
        "hang",
        byteArrayOf(1),
        tmp.resolve("h.png"),
        10,
        10,
        TerminalTheme.DARK,
        0L,
      )

    val startNanos = System.nanoTime()
    val error = assertFailsWith<IOException> { renderer.renderBatch(listOf(job)) }
    val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L

    assertThat(error.message).contains("timed out")
    assertThat(elapsedMs).isLessThan(10_000L)
  }

  @Test
  fun renderBatch_nonZeroExitCode_throwsIOExceptionWithDiagnosticOutput(@TempDir tmp: Path) {
    val testClasspath = System.getProperty("java.class.path")
    val renderer =
      SubprocessCmpReferenceRenderer(
        classpath = testClasspath,
        timeoutSeconds = 10L,
        mainClass = FailingChildMain::class.java.name,
      )
    val job =
      ReferenceRenderJob(
        "fail",
        byteArrayOf(1),
        tmp.resolve("f.png"),
        10,
        10,
        TerminalTheme.DARK,
        0L,
      )

    val error = assertFailsWith<IOException> { renderer.renderBatch(listOf(job)) }
    assertThat(error.message).contains("exited with code 7")
    assertThat(error.message).contains("simulated child failure")
  }

  @Test
  fun renderBatch_partialAndErrorResultRows_mapsToSuccessAndFailureOutcomes(@TempDir tmp: Path) {
    val testClasspath = System.getProperty("java.class.path")
    val renderer =
      SubprocessCmpReferenceRenderer(
        classpath = testClasspath,
        timeoutSeconds = 10L,
        mainClass = PartialResultsChildMain::class.java.name,
      )
    val jobs =
      listOf(
        ReferenceRenderJob(
          "ok_job",
          byteArrayOf(1),
          tmp.resolve("1.png"),
          10,
          10,
          TerminalTheme.DARK,
          0L,
        ),
        ReferenceRenderJob(
          "err_job",
          byteArrayOf(2),
          tmp.resolve("2.png"),
          10,
          10,
          TerminalTheme.DARK,
          0L,
        ),
        ReferenceRenderJob(
          "missing_job",
          byteArrayOf(3),
          tmp.resolve("3.png"),
          10,
          10,
          TerminalTheme.DARK,
          0L,
        ),
      )

    val outcomes = renderer.renderBatch(jobs)

    assertThat(outcomes["ok_job"]).isEqualTo(ReferenceRenderOutcome.Success)
    assertThat(outcomes["err_job"]).isEqualTo(ReferenceRenderOutcome.Failure("decode failed"))
    assertThat(outcomes["missing_job"])
      .isEqualTo(ReferenceRenderOutcome.Failure("Missing reference result"))
  }

  /** Helper main that prints without closing stdout and sleeps to test timeout enforcement. */
  object HangingChildMain {
    @JvmStatic
    fun main(args: Array<String>) {
      println("child-started-and-hanging")
      System.out.flush()
      Thread.sleep(60_000L)
    }
  }

  /** Helper main that writes a diagnostic line and exits with non-zero status 7. */
  object FailingChildMain {
    @JvmStatic
    fun main(args: Array<String>) {
      System.err.println("simulated child failure")
      kotlin.system.exitProcess(7)
    }
  }

  /** Helper main that writes mixed OK/ERR rows while omitting one job ID. */
  object PartialResultsChildMain {
    @JvmStatic
    fun main(args: Array<String>) {
      val resultsFile = Path.of(args[2])
      Files.writeString(resultsFile, "ok_job\tOK\nerr_job\tERR\tdecode failed\n", Charsets.UTF_8)
    }
  }
}
