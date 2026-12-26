package codes.ingram.rcli.lib

import com.google.common.truth.Truth.assertThat
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class UnixDomainSocketSupportTest {
  @Test
  fun openUnixSocketServer_endToEndNdjsonAndBinaryRoundTrip_exchangesMessagesAndUnlinksOnClose() {
    assumeTrue(UnixDomainSocketSupport.isSupported())
    val tempDir = Files.createTempDirectory("rcli-uds-")
    val socketPath = tempDir.resolve("s.sock")
    val executor = Executors.newSingleThreadExecutor()
    try {
      val protocol = StreamProtocol(initialViewport = EmbeddedViewport.of(columns = 20, rows = 8))
      val server = protocol.openUnixSocketServer(socketPath)
      val serverFuture = server.use { boundServer ->
        assertThat(Files.exists(socketPath, LinkOption.NOFOLLOW_LINKS)).isTrue()
        val accepted = executor.submit<Boolean> { boundServer.acceptAndServeOne() }
        UnixDomainSocketSupport.connect(socketPath).use { client ->
          val reader =
            BufferedReader(InputStreamReader(Channels.newInputStream(client), Charsets.UTF_8))
          val output = Channels.newOutputStream(client)

          val ready = StreamProtocol.decodeOutbound(reader.readLine())
          assertThat(ready).isInstanceOf(StreamOutboundMessage.Ready::class.java)

          StreamProtocol.writeBinaryDocumentFrame(output, encodeInteractiveActionsDocument())
          val report = StreamProtocol.decodeOutbound(reader.readLine())
          assertThat(report).isInstanceOf(StreamOutboundMessage.CompatibilityReport::class.java)
          val initialFrame = StreamProtocol.decodeOutbound(reader.readLine())
          assertThat(initialFrame).isInstanceOf(StreamOutboundMessage.Frame::class.java)

          output.write("""{"type":"key_event","key":"tab"}""".toByteArray(Charsets.UTF_8))
          output.write('\n'.code)
          output.flush()
          assertThat(StreamProtocol.decodeOutbound(reader.readLine()))
            .isEqualTo(StreamOutboundMessage.FocusChanged(10))
          assertThat(StreamProtocol.decodeOutbound(reader.readLine()))
            .isInstanceOf(StreamOutboundMessage.Frame::class.java)

          output.write("""{"type":"key_event","key":"enter"}""".toByteArray(Charsets.UTF_8))
          output.write('\n'.code)
          output.flush()
          val action1 = StreamProtocol.decodeOutbound(reader.readLine())
          val action2 = StreamProtocol.decodeOutbound(reader.readLine())
          val action3 = StreamProtocol.decodeOutbound(reader.readLine())
          val afterEnterFrame = StreamProtocol.decodeOutbound(reader.readLine())
          assertThat(listOf(action1, action2, action3))
            .containsExactly(
              StreamOutboundMessage.HostAction(actionId = 101, metadata = ""),
              StreamOutboundMessage.HostAction(actionId = 102, metadata = "metaPayload"),
              StreamOutboundMessage.HostAction(
                name = "submitAction",
                value = "77",
                valueType = "int",
              ),
            )
            .inOrder()
          assertThat(afterEnterFrame).isInstanceOf(StreamOutboundMessage.Frame::class.java)

          output.write("""{"type":"shutdown"}""".toByteArray(Charsets.UTF_8))
          output.write('\n'.code)
          output.flush()
        }
        assertThat(accepted.get(10, TimeUnit.SECONDS)).isTrue()
        accepted
      }
      assertThat(serverFuture.isDone).isTrue()
      assertThat(server.isClosed).isTrue()
      assertThat(Files.exists(socketPath, LinkOption.NOFOLLOW_LINKS)).isFalse()
      // Idempotent close must remain safe after unlinking.
      server.close()
    } finally {
      executor.shutdownNow()
      Files.deleteIfExists(socketPath)
      Files.deleteIfExists(tempDir)
    }
  }

  @Test
  fun openServer_staleSocketAndNonSocketCollisions_unlinksStaleAndProtectsRegularEntries() {
    assumeTrue(UnixDomainSocketSupport.isSupported())
    val tempDir = Files.createTempDirectory("rcli-uds-")
    val stalePath = tempDir.resolve("stale.sock")
    val regularFile = tempDir.resolve("keep.txt")
    val directoryPath = tempDir.resolve("keep-dir")
    try {
      // Create a genuine stale Unix domain socket file by closing channel without unlinking.
      UnixDomainSocketSupport.openServer(stalePath).close()
      assertThat(Files.exists(stalePath, LinkOption.NOFOLLOW_LINKS)).isTrue()

      // Rebinding must unlink the stale socket and succeed.
      UnixDomainSocketSupport.openServer(stalePath).use { rebound ->
        assertThat(rebound.isOpen).isTrue()
        assertThat(rebound.isBlocking).isTrue()
      }

      // Negative control: existing regular file must fail with IOException and remain untouched.
      Files.writeString(regularFile, "do-not-delete")
      assertThrows<IOException> { UnixDomainSocketSupport.openServer(regularFile) }
      assertThat(Files.readString(regularFile)).isEqualTo("do-not-delete")

      // Negative control: existing directory must fail with IOException and remain untouched.
      Files.createDirectory(directoryPath)
      assertThrows<IOException> { UnixDomainSocketSupport.openServer(directoryPath) }
      assertThat(Files.isDirectory(directoryPath)).isTrue()
    } finally {
      Files.deleteIfExists(stalePath)
      Files.deleteIfExists(regularFile)
      Files.deleteIfExists(directoryPath)
      Files.deleteIfExists(tempDir)
    }
  }

  @Test
  fun openServerAndConnect_invalidOrTooLongSocketPaths_throwIllegalArgument() {
    assumeTrue(UnixDomainSocketSupport.isSupported())
    assertThrows<IllegalArgumentException> { UnixDomainSocketSupport.openServer(Path.of("")) }
    assertThrows<IllegalArgumentException> { UnixDomainSocketSupport.connect(Path.of("   ")) }

    val tooLongAscii = Path.of("/tmp/" + "a".repeat(100)) // 105 UTF-8 bytes > 104 limit.
    assertThrows<IllegalArgumentException> { UnixDomainSocketSupport.openServer(tooLongAscii) }
    assertThrows<IllegalArgumentException> { UnixDomainSocketSupport.connect(tooLongAscii) }

    // 35 CJK chars = 105 UTF-8 bytes despite only 35 UTF-16 code units.
    val tooLongUtf8 = Path.of("/" + "中".repeat(35))
    assertThrows<IllegalArgumentException> { UnixDomainSocketSupport.openServer(tooLongUtf8) }

    // Exact 104-byte boundary must pass validation (and fail with IOException on missing socket).
    val exact104 = Path.of("/tmp/" + "b".repeat(99))
    assertThat(exact104.toString().toByteArray(Charsets.UTF_8).size).isEqualTo(104)
    assertThrows<IOException> { UnixDomainSocketSupport.connect(exact104) }
  }

  @Test
  fun serveUntilClosed_closedWhileWaitingForAccept_exitsCleanlyAndUnlinksSocket() {
    assumeTrue(UnixDomainSocketSupport.isSupported())
    val tempDir = Files.createTempDirectory("rcli-uds-")
    val socketPath = tempDir.resolve("loop.sock")
    val executor = Executors.newSingleThreadExecutor()
    try {
      val protocol = StreamProtocol(initialViewport = EmbeddedViewport.of(columns = 16, rows = 4))
      val server = protocol.openUnixSocketServer(socketPath)
      val loopFuture = executor.submit { server.serveUntilClosed() }
      // Serve one quick client, then close the server while it waits for a second client.
      UnixDomainSocketSupport.connect(socketPath).use { client ->
        val reader =
          BufferedReader(InputStreamReader(Channels.newInputStream(client), Charsets.UTF_8))
        val output = Channels.newOutputStream(client)
        assertThat(StreamProtocol.decodeOutbound(reader.readLine()))
          .isInstanceOf(StreamOutboundMessage.Ready::class.java)
        output.write("""{"type":"shutdown"}""".toByteArray(Charsets.UTF_8))
        output.write('\n'.code)
        output.flush()
      }
      server.close()
      loopFuture.get(10, TimeUnit.SECONDS)
      assertThat(server.isClosed).isTrue()
      assertThat(Files.exists(socketPath, LinkOption.NOFOLLOW_LINKS)).isFalse()
    } finally {
      executor.shutdownNow()
      Files.deleteIfExists(socketPath)
      Files.deleteIfExists(tempDir)
    }
  }
}
