package codes.ingram.rcli.app

import codes.ingram.rcli.lib.StreamInboundMessage
import codes.ingram.rcli.lib.StreamProtocol
import codes.ingram.rcli.lib.UnixDomainSocketSupport
import com.github.ajalt.clikt.testing.test
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.channels.Channels
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class StreamCommandTest {
  @TempDir lateinit var tempDir: Path

  @Test
  fun stream_stdioNdjsonSession_emitsReadyCompatibilityAndFrameMessages() {
    val docBase64 = Base64.getEncoder().encodeToString(encodeRichSampleDocument("Streamed Hello"))
    val inbound =
      listOf(
          StreamProtocol.encodeInbound(StreamInboundMessage.LoadDocument(docBase64)),
          StreamProtocol.encodeInbound(StreamInboundMessage.Shutdown),
        )
        .joinToString("\n", postfix = "\n")
    val input = ByteArrayInputStream(inbound.toByteArray(StandardCharsets.UTF_8))
    val output = ByteArrayOutputStream()

    val result =
      StreamCommand(input = input, output = output, envLookup = { null })
        .test("--profile standard --inline")

    assertThat(result.statusCode).isEqualTo(0)
    val lines =
      output.toString(StandardCharsets.UTF_8).trim().split('\n').filter { it.isNotBlank() }
    val types = lines.map { Json.parseToJsonElement(it).jsonObject["type"]!!.jsonPrimitive.content }
    assertThat(types).containsAtLeast("ready", "compatibility_report", "frame").inOrder()
    assertThat(lines.first()).contains("\"profileId\":\"standard\"")
    assertThat(lines.last()).contains("Streamed Hello")
  }

  @Test
  fun stream_autoProfileWithKittyEnv_announcesKittyProfile() {
    val inbound = StreamProtocol.encodeInbound(StreamInboundMessage.Shutdown) + "\n"
    val input = ByteArrayInputStream(inbound.toByteArray(StandardCharsets.UTF_8))
    val output = ByteArrayOutputStream()

    val result =
      StreamCommand(
          input = input,
          output = output,
          envLookup = { key -> if (key == "KITTY_WINDOW_ID") "1" else null },
        )
        .test("--profile auto")

    assertThat(result.statusCode).isEqualTo(0)
    val readyLine = output.toString(StandardCharsets.UTF_8).trim().lineSequence().first()
    val readyJson = Json.parseToJsonElement(readyLine).jsonObject
    assertThat(readyJson["type"]!!.jsonPrimitive.content).isEqualTo("ready")
    assertThat(readyJson["profileId"]!!.jsonPrimitive.content).isEqualTo("kitty")
  }

  @Test
  fun stream_unixSocketOption_servesSingleClientAndCleansUpSocket() {
    assumeTrue(UnixDomainSocketSupport.isSupported())
    val socketPath = tempDir.resolve("rcli.sock")
    val started = CountDownLatch(1)
    var statusCode = -1
    val serverThread =
      thread(name = "rcli-stream-socket-test") {
        started.countDown()
        val res =
          StreamCommand(acceptSingleConnection = true, envLookup = { null })
            .test("--socket $socketPath --profile standard")
        statusCode = res.statusCode
      }
    assertThat(started.await(2, TimeUnit.SECONDS)).isTrue()

    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
    while (!Files.exists(socketPath) && System.nanoTime() < deadline) {
      Thread.sleep(15)
    }
    assertThat(Files.exists(socketPath)).isTrue()

    UnixDomainSocketSupport.connect(socketPath).use { channel ->
      val out = Channels.newOutputStream(channel)
      val input = Channels.newInputStream(channel).bufferedReader(StandardCharsets.UTF_8)
      val readyLine = input.readLine()
      assertThat(readyLine).contains("\"type\":\"ready\"")
      val shutdown = StreamProtocol.encodeInbound(StreamInboundMessage.Shutdown) + "\n"
      out.write(shutdown.toByteArray(StandardCharsets.UTF_8))
      out.flush()
    }

    serverThread.join(3_000)
    assertThat(serverThread.isAlive).isFalse()
    assertThat(statusCode).isEqualTo(0)
  }

  @Test
  fun stream_invalidProfileFlag_exitsNonZero() {
    val result =
      StreamCommand(
          input = ByteArrayInputStream(ByteArray(0)),
          output = ByteArrayOutputStream(),
        )
        .test("--profile bogus")

    assertThat(result.statusCode).isNotEqualTo(0)
    assertThat(result.stderr).contains("bogus")
  }
}
