package codes.ingram.rcli.lib

import com.google.common.truth.Truth.assertThat
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

class UnixDomainSocketSupportTest {
  @Test
  fun openServer_roundTripWithClient_exchangesDataAndUnlinksOnClose() {
    assumeTrue(UnixDomainSocketSupport.isSupported())
    withTempDir { dir ->
      val socketPath = dir.resolve("echo.sock")
      val serverError = AtomicReference<Throwable?>()
      val accepted = AtomicBoolean(false)

      UnixSocketStreamServer.bind(socketPath).use { server ->
        assertThat(server.socketPath).isEqualTo(socketPath)
        assertThat(server.isClosed).isFalse()
        assertThat(Files.exists(socketPath, LinkOption.NOFOLLOW_LINKS)).isTrue()

        val serverThread = Thread {
          try {
            accepted.set(
              server.acceptOne { input, output ->
                val line = BufferedReader(InputStreamReader(input, Charsets.UTF_8)).readLine()
                OutputStreamWriter(output, Charsets.UTF_8).apply {
                  write("ack:$line\n")
                  flush()
                }
              },
            )
          } catch (failure: IOException) {
            serverError.set(failure)
          }
        }
          .apply { start() }

        val response = sendLineAndReadResponse(socketPath, "ping")
        serverThread.join(TEST_TIMEOUT_MS)

        assertThat(serverThread.isAlive).isFalse()
        assertThat(serverError.get()).isNull()
        assertThat(accepted.get()).isTrue()
        assertThat(response).isEqualTo("ack:ping")
      }

      assertThat(Files.exists(socketPath, LinkOption.NOFOLLOW_LINKS)).isFalse()
    }
  }

  @Test
  fun openServer_staleDeadSocketFile_unlinksAndRebinds() {
    assumeTrue(UnixDomainSocketSupport.isSupported())
    withTempDir { dir ->
      val socketPath = dir.resolve("stale.sock")
      // Bind and close raw channel without unlinking to leave a real dead S_IFSOCK inode.
      UnixDomainSocketSupport.openServer(socketPath).close()
      assertThat(Files.exists(socketPath, LinkOption.NOFOLLOW_LINKS)).isTrue()

      UnixSocketStreamServer.bind(socketPath).use { server ->
        val serverThread = Thread {
          server.acceptOne { input, output ->
            val line = BufferedReader(InputStreamReader(input, Charsets.UTF_8)).readLine()
            OutputStreamWriter(output, Charsets.UTF_8).apply {
              write("rebound:$line\n")
              flush()
            }
          }
        }
          .apply { start() }

        val response = sendLineAndReadResponse(socketPath, "hello")
        serverThread.join(TEST_TIMEOUT_MS)

        assertThat(serverThread.isAlive).isFalse()
        assertThat(response).isEqualTo("rebound:hello")
      }

      assertThat(Files.exists(socketPath, LinkOption.NOFOLLOW_LINKS)).isFalse()
    }
  }

  @Test
  fun openServer_activeListeningSocket_throwsAndKeepsLiveServerHealthy() {
    assumeTrue(UnixDomainSocketSupport.isSupported())
    withTempDir { dir ->
      val socketPath = dir.resolve("live.sock")
      val serverErrors = CopyOnWriteArrayList<IOException>()

      UnixSocketStreamServer.bind(socketPath).use { liveServer ->
        val serverThread = Thread {
          liveServer.serveUntilClosed(onClientError = { serverErrors.add(it) }) { input, output ->
            val line =
              BufferedReader(InputStreamReader(input, Charsets.UTF_8)).readLine()
                ?: return@serveUntilClosed
            OutputStreamWriter(output, Charsets.UTF_8).apply {
              write("alive:$line\n")
              flush()
            }
          }
        }
          .apply { start() }

        val collision = assertFailsWith<IOException> { UnixSocketStreamServer.bind(socketPath) }
        assertThat(collision.message).contains("active listener")
        assertThat(Files.exists(socketPath, LinkOption.NOFOLLOW_LINKS)).isTrue()

        val response = sendLineAndReadResponse(socketPath, "still-here")
        assertThat(response).isEqualTo("alive:still-here")

        liveServer.close()
        serverThread.join(TEST_TIMEOUT_MS)
        assertThat(serverThread.isAlive).isFalse()
        assertThat(serverErrors).isEmpty()
      }
    }
  }

  @Test
  fun openServer_regularFileCollision_throwsAndPreservesFile() {
    assumeTrue(UnixDomainSocketSupport.isSupported())
    withTempDir { dir ->
      val regularFile = dir.resolve("regular.sock")
      Files.writeString(regularFile, "do-not-delete")

      assertFailsWith<IOException> { UnixDomainSocketSupport.openServer(regularFile) }

      assertThat(Files.isRegularFile(regularFile, LinkOption.NOFOLLOW_LINKS)).isTrue()
      assertThat(Files.readString(regularFile)).isEqualTo("do-not-delete")
    }
  }

  @Test
  fun openServer_symlinkCollision_throwsAndPreservesSymlink() {
    assumeTrue(UnixDomainSocketSupport.isSupported())
    withTempDir { dir ->
      val target = dir.resolve("target.txt")
      Files.writeString(target, "keep-target")
      val symlink = dir.resolve("link.sock")
      Files.createSymbolicLink(symlink, target)

      assertFailsWith<IOException> { UnixDomainSocketSupport.openServer(symlink) }

      assertThat(Files.isSymbolicLink(symlink)).isTrue()
      assertThat(Files.readString(target)).isEqualTo("keep-target")
    }
  }

  @Test
  fun openServer_fifoNamedPipeCollision_throwsAndPreservesFifo() {
    assumeTrue(UnixDomainSocketSupport.isSupported())
    withTempDir { dir ->
      val fifoPath = dir.resolve("pipe.sock")
      val process = ProcessBuilder("mkfifo", fifoPath.toString()).redirectErrorStream(true).start()
      assumeTrue(
        process.waitFor(TEST_TIMEOUT_MS, TimeUnit.MILLISECONDS) && process.exitValue() == 0,
      )

      val modeBefore = Files.getAttribute(fifoPath, "unix:mode", LinkOption.NOFOLLOW_LINKS) as Int
      assertThat(modeBefore and POSIX_FILE_TYPE_MASK).isEqualTo(POSIX_FIFO_TYPE)

      assertFailsWith<IOException> { UnixDomainSocketSupport.openServer(fifoPath) }

      assertThat(Files.exists(fifoPath, LinkOption.NOFOLLOW_LINKS)).isTrue()
      val modeAfter = Files.getAttribute(fifoPath, "unix:mode", LinkOption.NOFOLLOW_LINKS) as Int
      assertThat(modeAfter and POSIX_FILE_TYPE_MASK).isEqualTo(POSIX_FIFO_TYPE)
    }
  }

  @Test
  fun openServer_directoryCollision_throwsAndPreservesDirectory() {
    assumeTrue(UnixDomainSocketSupport.isSupported())
    withTempDir { dir ->
      val subDir = Files.createDirectory(dir.resolve("dir.sock"))

      assertFailsWith<IOException> { UnixDomainSocketSupport.openServer(subDir) }

      assertThat(Files.isDirectory(subDir, LinkOption.NOFOLLOW_LINKS)).isTrue()
    }
  }

  @Test
  fun openServer_utf8PathLengthBoundary_accepts104AndRejectsOverLimitAndBlank() {
    assumeTrue(UnixDomainSocketSupport.isSupported())
    withTempDir { dir ->
      val prefixBytes = (dir.toString() + "/").toByteArray(Charsets.UTF_8).size
      val remainingFor104 = UnixDomainSocketSupport.MAX_UNIX_SOCKET_PATH_BYTES - prefixBytes
      assumeTrue(remainingFor104 >= 10)

      val exact104 = dir.resolve("a".repeat(remainingFor104))
      assertThat(exact104.toString().toByteArray(Charsets.UTF_8).size)
        .isEqualTo(UnixDomainSocketSupport.MAX_UNIX_SOCKET_PATH_BYTES)
      UnixSocketStreamServer.bind(exact104).use { server ->
        assertThat(Files.exists(server.socketPath, LinkOption.NOFOLLOW_LINKS)).isTrue()
      }
      assertThat(Files.exists(exact104, LinkOption.NOFOLLOW_LINKS)).isFalse()

      val over105Ascii = dir.resolve("a".repeat(remainingFor104 + 1))
      assertFailsWith<IllegalArgumentException> { UnixDomainSocketSupport.openServer(over105Ascii) }

      // Each 'é' is 1 UTF-16 char but 2 UTF-8 bytes; verify UTF-8 byte count is enforced.
      val multiByteCount = (remainingFor104 / 2) + 1
      val overUtf8MultiByte = dir.resolve("é".repeat(multiByteCount))
      assertThat(overUtf8MultiByte.toString().length)
        .isLessThan(UnixDomainSocketSupport.MAX_UNIX_SOCKET_PATH_BYTES)
      assertThat(overUtf8MultiByte.toString().toByteArray(Charsets.UTF_8).size)
        .isGreaterThan(UnixDomainSocketSupport.MAX_UNIX_SOCKET_PATH_BYTES)
      assertFailsWith<IllegalArgumentException> {
        UnixDomainSocketSupport.openServer(overUtf8MultiByte)
      }

      assertFailsWith<IllegalArgumentException> { UnixDomainSocketSupport.openServer(Path.of("")) }
      assertFailsWith<IllegalArgumentException> {
        UnixDomainSocketSupport.openServer(Path.of("   "))
      }
    }
  }

  @Test
  fun close_idleConnectedClient_unblocksHandlerAndRemovesSocketFile() {
    assumeTrue(UnixDomainSocketSupport.isSupported())
    withTempDir { dir ->
      val socketPath = dir.resolve("idle.sock")
      val handlerEntered = CountDownLatch(1)
      val serverError = AtomicReference<Throwable?>()

      val server = UnixSocketStreamServer.bind(socketPath)
      val serverThread = Thread {
        try {
          server.acceptOne { input, _ ->
            handlerEntered.countDown()
            // Block waiting for data from an idle client that never writes.
            input.read()
          }
        } catch (failure: IOException) {
          serverError.set(failure)
        }
      }
        .apply { start() }

      UnixDomainSocketSupport.connect(socketPath).use {
        assertThat(handlerEntered.await(TEST_TIMEOUT_MS, TimeUnit.MILLISECONDS)).isTrue()

        server.close()
        serverThread.join(TEST_TIMEOUT_MS)

        assertThat(serverThread.isAlive).isFalse()
        assertThat(serverError.get()).isNull()
        assertThat(server.isClosed).isTrue()
        assertThat(Files.exists(socketPath, LinkOption.NOFOLLOW_LINKS)).isFalse()
      }
    }
  }

  @Test
  fun serveUntilClosed_multipleClientsAndHandlerError_reportsErrorAndContinuesServing() {
    assumeTrue(UnixDomainSocketSupport.isSupported())
    withTempDir { dir ->
      val socketPath = dir.resolve("multi.sock")
      val reportedErrors = CopyOnWriteArrayList<IOException>()
      val clientCount = AtomicInteger(0)

      val server = UnixSocketStreamServer.bind(socketPath)
      val serverThread = Thread {
        server.serveUntilClosed(onClientError = { reportedErrors.add(it) }) { input, output ->
          val index = clientCount.incrementAndGet()
          if (index == 1) {
            throw IOException("simulated client failure")
          }
          val line = BufferedReader(InputStreamReader(input, Charsets.UTF_8)).readLine()
          OutputStreamWriter(output, Charsets.UTF_8).apply {
            write("echo:$line\n")
            flush()
          }
        }
      }
        .apply { start() }

      // Client 1 triggers handler IOException; wait until the server closes the connection.
      UnixDomainSocketSupport.connect(socketPath).use { client ->
        assertThat(Channels.newInputStream(client).read()).isEqualTo(-1)
      }

      val secondResponse = sendLineAndReadResponse(socketPath, "hello")
      val thirdResponse = sendLineAndReadResponse(socketPath, "world")

      server.close()
      serverThread.join(TEST_TIMEOUT_MS)

      assertThat(serverThread.isAlive).isFalse()
      assertThat(reportedErrors).hasSize(1)
      assertThat(reportedErrors[0].message).isEqualTo("simulated client failure")
      assertThat(secondResponse).isEqualTo("echo:hello")
      assertThat(thirdResponse).isEqualTo("echo:world")
      assertThat(Files.exists(socketPath, LinkOption.NOFOLLOW_LINKS)).isFalse()
    }
  }

  @Test
  fun close_calledTwice_isIdempotentAndAcceptOneReturnsFalse() {
    assumeTrue(UnixDomainSocketSupport.isSupported())
    withTempDir { dir ->
      val socketPath = dir.resolve("idempotent.sock")
      val server = UnixSocketStreamServer.bind(socketPath)
      server.close()
      server.close()

      assertThat(server.isClosed).isTrue()
      val handlerInvoked = AtomicBoolean(false)
      assertThat(server.acceptOne { _, _ -> handlerInvoked.set(true) }).isFalse()
      assertThat(handlerInvoked.get()).isFalse()
    }
  }

  private fun sendLineAndReadResponse(socketPath: Path, payload: String): String =
    UnixDomainSocketSupport.connect(socketPath).use { channel ->
      OutputStreamWriter(Channels.newOutputStream(channel), Charsets.UTF_8).apply {
        write("$payload\n")
        flush()
      }
      BufferedReader(InputStreamReader(Channels.newInputStream(channel), Charsets.UTF_8)).readLine()
    }

  private fun withTempDir(block: (Path) -> Unit) {
    val dir = Files.createTempDirectory("rcli-uds-")
    try {
      block(dir)
    } finally {
      Files.walk(dir).sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
    }
  }

  private companion object {
    const val TEST_TIMEOUT_MS: Long = 5_000L
    const val POSIX_FILE_TYPE_MASK: Int = 0xF000
    const val POSIX_FIFO_TYPE: Int = 0x1000
  }
}
