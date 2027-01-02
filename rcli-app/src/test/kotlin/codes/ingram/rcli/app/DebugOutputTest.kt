package codes.ingram.rcli.app

import codes.ingram.rcli.lib.StreamInboundMessage
import codes.ingram.rcli.lib.StreamProtocol
import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.testing.test
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Path
import java.util.Base64
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class DebugOutputTest {
  @TempDir lateinit var tempDir: Path

  @Test
  fun stream_documentPrintsDebugMessages_keepsThemOffStandardOutput() {
    val document = Base64.getEncoder().encodeToString(encodeDebugMessageDocument())
    val input =
      listOf(StreamInboundMessage.LoadDocument(document), StreamInboundMessage.Shutdown)
        .joinToString("") { StreamProtocol.encodeInbound(it) + "\n" }
    val output = ByteArrayOutputStream()
    val command =
      StreamCommand(input = input.byteInputStream(), output = output, envLookup = { null })

    assertDebugOutputOnStderr(command, "--profile standard")

    assertThat(output.toString(Charsets.UTF_8)).contains("\"type\":\"frame\"")
  }

  @Test
  fun render_documentPrintsDebugMessages_keepsThemOffStandardOutput() {
    assertDebugOutputOnStderr(RenderCommand(), documentFile())
  }

  @Test
  fun inspect_documentPrintsDebugMessages_keepsThemOffStandardOutput() {
    assertDebugOutputOnStderr(InspectCommand(), "--layout ${documentFile()}")
  }

  private fun documentFile(): String =
    writeFixtureFile(tempDir, "noisy.rc", encodeDebugMessageDocument()).toString()

  private fun assertDebugOutputOnStderr(command: CliktCommand, arguments: String) {
    val standardOutput = System.out
    val standardError = System.err
    val printed = ByteArrayOutputStream()
    val errors = ByteArrayOutputStream()
    val capture = PrintStream(printed, true)
    System.setOut(capture)
    System.setErr(PrintStream(errors, true))
    try {
      val result = command.test(arguments)

      assertThat(result.statusCode).isEqualTo(0)
      assertThat(System.out).isSameInstanceAs(capture)
    } finally {
      System.setOut(standardOutput)
      System.setErr(standardError)
    }
    assertThat(printed.toString()).isEmpty()
    // Proves that the document does print.
    assertThat(errors.toString()).contains("Debug message")
  }
}
