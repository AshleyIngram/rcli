package codes.ingram.rcli.app

import com.github.ajalt.clikt.testing.test
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.Test
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir

class RexLuaStreamIntegrationTest {
  @Test
  fun rcliStream_withRexLuaFormDocument_rendersUpdatesVariableTriggersHostActionAndResizes(
    @TempDir tempDir: Path,
  ) {
    val rcPath = tempDir.resolve("form.rc")
    Files.write(rcPath, DemoDocuments.build("form"))
    runRexLuaE2eScenario("form_lifecycle", rcPath, tempDir)
  }

  @Test
  fun rcliStream_withRexLuaInvalidDocument_surfacesInvalidDocumentError(@TempDir tempDir: Path) {
    val rcPath = tempDir.resolve("corrupt.rc")
    Files.write(rcPath, byteArrayOf(0x00, 0x01, 0x02, 0x03, 0x04))
    runRexLuaE2eScenario("invalid_document", rcPath, tempDir)
  }

  private fun runRexLuaE2eScenario(scenario: String, rcPath: Path, tempDir: Path) {
    val luaBin = findLua51()
    if (luaBin == null) {
      if (System.getenv("CI") == "true") {
        error("lua5.1 must be installed in CI to run RexLuaStreamIntegrationTest")
      }
      assumeTrue(false, "Skipping Rex Lua E2E test: lua5.1 not found on PATH")
      return
    }

    val scriptPath = resolveE2eScript()
    val stderrFile = tempDir.resolve("lua-$scenario.stderr")
    val process =
      ProcessBuilder(luaBin, scriptPath.toString(), scenario, rcPath.toString())
        .redirectError(stderrFile.toFile())
        .start()

    val serverExitCode = AtomicInteger(-1)
    val serverError = AtomicReference<Throwable?>(null)
    val serverThread =
      thread(name = "rcli-stream-e2e-$scenario") {
        try {
          val cmd =
            StreamCommand(
              input = process.inputStream,
              output = process.outputStream,
              envLookup = { null },
            )
          serverExitCode.set(cmd.test("--profile standard").statusCode)
        } catch (t: Throwable) {
          serverError.set(t)
        } finally {
          runCatching { process.outputStream.close() }
        }
      }

    try {
      val finished = process.waitFor(PROCESS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
      if (!finished) {
        process.destroyForcibly()
      }
      serverThread.join(TimeUnit.SECONDS.toMillis(5))
      val stderrText = if (Files.exists(stderrFile)) Files.readString(stderrFile).trim() else ""
      assertWithMessage("lua5.1 E2E scenario '$scenario' timed out:\n$stderrText")
        .that(finished)
        .isTrue()
      assertWithMessage("rcli stream server thread did not terminate")
        .that(serverThread.isAlive)
        .isFalse()
      assertThat(serverError.get()).isNull()
      assertWithMessage("lua5.1 E2E scenario '$scenario' failed:\n$stderrText")
        .that(process.exitValue())
        .isEqualTo(0)
      assertThat(serverExitCode.get()).isEqualTo(0)
    } finally {
      if (process.isAlive) process.destroyForcibly()
    }
  }

  private fun resolveE2eScript(): Path {
    val candidates =
      listOf(
        Path.of("integrations/rex/rcli_e2e_test.lua"),
        Path.of("../integrations/rex/rcli_e2e_test.lua"),
      )
    return candidates.firstOrNull { Files.isRegularFile(it) }?.toAbsolutePath()?.normalize()
      ?: error(
        "Could not locate integrations/rex/rcli_e2e_test.lua from ${Path.of("").toAbsolutePath()}",
      )
  }

  private fun findLua51(): String? {
    val pathEnv = System.getenv("PATH") ?: return null
    for (dir in pathEnv.split(java.io.File.pathSeparatorChar)) {
      if (dir.isEmpty()) continue
      val candidate = Path.of(dir, "lua5.1")
      if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
        return candidate.toString()
      }
    }
    return null
  }

  companion object {
    private const val PROCESS_TIMEOUT_SECONDS: Long = 15L
  }
}
