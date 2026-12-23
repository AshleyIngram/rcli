package codes.ingram.rcli.app

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.RcProfiles
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.Header
import androidx.compose.remote.core.operations.utilities.AnimatedFloatExpression
import androidx.compose.remote.creation.RemoteComposeContext
import androidx.compose.remote.creation.RemoteComposeWriter
import androidx.compose.remote.creation.profile.Profile
import com.github.ajalt.clikt.testing.test
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.PrintStream
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.writeBytes
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir

class PlayCommandTest {
  @TempDir lateinit var directory: Path

  private val clock = TestClock()
  private val output = ByteArrayOutputStream()
  private val sleeps = mutableListOf<Long>()
  private val command = PlayCommand(output, clock, ::sleep)

  @Test
  fun play_withoutAnimate_printsOneFrameAndEndsTheLine() {
    val result = command.test("--columns", "20", "--rows", "5", document("color"))

    assertThat(result.statusCode).isEqualTo(0)
    assertThat(sleeps).isEmpty()
    assertThat(text().split("\r\n")).hasSize(6)
    assertThat(text()).endsWith("\r\n")
  }

  @Test
  fun play_animate_playsForTheSecondsAsked() {
    val args = arrayOf("--columns", "20", "--rows", "20", "--animate", "2", "--fps", "4")

    val result = command.test(*args, document("color"))

    assertThat(result.statusCode).isEqualTo(0)
    assertThat(sleeps).isEqualTo(List(8) { 250L })
    // Redrawn in place: only the first frame and the end add lines.
    assertThat(text().split("\r\n")).hasSize(21)
    assertThat(text()).containsMatch("\u001b\\[\\d+A")
  }

  @Test
  fun play_colorNone_writesNoColors() {
    command.test("--color", "none", document("color"))

    assertThat(text()).doesNotContain("\u001b[38;")
    assertThat(text()).doesNotContain("\u001b[48;")
  }

  @Test
  fun play_notADocument_failsWithoutDrawing() {
    val file = directory.resolve("notes.rc").apply { writeBytes("hello".toByteArray()) }

    val result = command.test(file.toString())

    assertThat(result.statusCode).isEqualTo(1)
    assertThat(result.stderr).contains("not a readable RemoteCompose document")
    assertThat(output.size()).isEqualTo(0)
  }

  @Test
  fun play_documentPrintsDebugMessages_keepsThemOutOfThePicture() {
    val standardOutput = System.out
    val printed = ByteArrayOutputStream()
    System.setOut(PrintStream(printed, true))
    try {
      command.test("--rows", "4", document("flow_control_checks_test_conditional"))
    } finally {
      System.setOut(standardOutput)
    }

    assertThat(printed.toString()).isEmpty()
    assertThat(output.size()).isGreaterThan(0)
  }

  @Test
  fun play_readerGoes_stopsPlayingQuietly() {
    // The second document never changes, so only a probe can notice.
    for (name in listOf("color", "c_box")) {
      val started = clock.nanoTime()
      val command = PlayCommand(failingAfterFirstWrite("Broken pipe"), clock, ::advance)

      val result = command.test("--animate", "60", document(name))

      assertThat(result.statusCode).isEqualTo(0)
      assertThat(clock.nanoTime() - started).isLessThan(TimeUnit.SECONDS.toNanos(5))
    }
  }

  @Test
  fun play_writeFails_reportsIt() {
    val command = PlayCommand(failingAfterFirstWrite("No space left on device"), clock, ::advance)

    val result = command.test("--animate", "60", document("color"))

    assertThat(result.statusCode).isEqualTo(1)
    assertThat(result.stderr).contains("No space left on device")
  }

  @Test
  fun play_memoryRunsOut_reportsIt() {
    val command = PlayCommand(output, clock) { throw OutOfMemoryError() }

    val result = command.test("--animate", "60", document("color"))

    assertThat(result.statusCode).isEqualTo(1)
    assertThat(result.stderr).contains("more memory")
  }

  @Test
  fun play_playbackAndWritesFail_reportsThePlaybackFailure() {
    val command = PlayCommand(failingAfterFirstWrite("Broken pipe"), clock) { error("playback") }

    assertThrows<IllegalStateException> { command.test("--animate", "5", document("color")) }
  }

  @Test
  fun play_slowFrames_sleepsOnlyForTheRemainder() {
    val slow =
      object : ByteArrayOutputStream() {
        override fun flush() = clock.advanceByMillis(100)
      }
    val command = PlayCommand(slow, clock, ::sleep)

    command.test("--animate", "1", "--fps", "4", document("color"))

    assertThat(sleeps.first()).isEqualTo(150L)
  }

  @Test
  fun main_terminatedWhilePlaying_resetsTheTerminal() {
    val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
    val classPath = System.getProperty("java.class.path")
    val main = "codes.ingram.rcli.app.MainKt"
    val process =
      ProcessBuilder(java, "-cp", classPath, main, "play", "--animate", "60", document("color"))
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()
    val drawn = ByteArrayOutputStream()
    drawn.write(process.inputStream.read())

    // Process.destroy would also close the pipe being read here.
    process.toHandle().destroy()
    process.inputStream.copyTo(drawn)

    assertThat(drawn.toString(Charsets.UTF_8.name())).endsWith("\u001b[0m\r\n")
  }

  @Test
  fun play_documentSettles_drawsOnlyOnce() {
    var frames = 0
    val counting =
      object : ByteArrayOutputStream() {
        override fun write(b: ByteArray, off: Int, len: Int) {
          if (len > 2) frames++
          super.write(b, off, len)
        }
      }
    val command = PlayCommand(counting, clock, ::sleep)

    command.test("--animate", "3", "--fps", "10", document("c_box"))

    assertThat(frames).isEqualTo(1)
    // Woken only to check that the reader is still there.
    assertThat(sleeps).isEqualTo(List(3) { 1000L })
  }

  @Test
  fun play_documentChangesEachSecond_waitsForItsWakes() {
    val file = directory.resolve("seconds.rc").apply { writeBytes(secondsBar()) }

    command.test("--columns", "80", "--animate", "3", "--fps", "10", file.toString())

    // The first frame, then moves up the picture to redraw the bar as it grows.
    assertThat(Regex("\u001b\\[\\d+A").findAll(text()).count()).isAtLeast(2)
    assertThat(sleeps.sum()).isEqualTo(3000L)
    assertThat(sleeps).doesNotContain(100L)
  }

  @Test
  fun write_afterInterrupt_writesNothing() {
    InlineOutput(output).use {
      it.interrupt()
      val reset = text()

      it.write("picture")

      assertThat(text()).isEqualTo(reset)
    }
  }

  @Test
  fun play_playbackFails_endsTheLineBelowThePicture() {
    val command = PlayCommand(output, clock) { error("interrupted") }

    assertThrows<IllegalStateException> { command.test("--animate", "5", document("color")) }

    assertThat(text()).endsWith("\r\n")
  }

  @Test
  fun interrupt_readerNeverReads_returnsAndStopsWrites() {
    val writing = CountDownLatch(1)
    val release = CountDownLatch(1)
    val stuck =
      object : OutputStream() {
        override fun write(b: Int) = release.await()

        override fun write(b: ByteArray, off: Int, len: Int) {
          writing.countDown()
          release.await()
        }
      }
    InlineOutput(stuck).use { output ->
      val writer = thread(isDaemon = true) { output.write("picture") }
      writing.await()

      assertTimeoutPreemptively(Duration.ofSeconds(5)) {
        output.interrupt()
        // Dropped at once, although the first write still holds the stream.
        output.write("late")
      }

      release.countDown()
      writer.join()
    }
  }

  private fun sleep(nanos: Long) {
    sleeps += nanos / 1_000_000
    advance(nanos)
  }

  private fun advance(nanos: Long) = clock.advanceByMillis(nanos / 1_000_000)

  private fun failingAfterFirstWrite(message: String): OutputStream =
    object : OutputStream() {
      private var writes = 0

      override fun write(b: Int) = throw IOException(message)

      override fun write(b: ByteArray, off: Int, len: Int) {
        if (++writes > 1) throw IOException(message)
      }
    }

  /** A bar whose length is the clock's seconds, so it changes, and asks to wake, once a second. */
  private fun secondsBar(): ByteArray {
    val profile =
      Profile(
        CoreDocument.getDocumentApiLevel(),
        RcProfiles.PROFILE_ANDROIDX,
        RcPlatformServices.None,
      ) { info, profile, callback ->
        RemoteComposeWriter(info, null, profile, callback)
      }
    return RemoteComposeContext(
        RemoteComposeWriter.HTag(Header.DOC_WIDTH, 640),
        RemoteComposeWriter.HTag(Header.DOC_HEIGHT, 320),
        profile = profile,
      ) {
        writer.rcPaint.setColor(0xFF666666.toInt()).commit()
        val length =
          writer.floatExpression(RemoteContext.FLOAT_TIME_IN_SEC, 100f, AnimatedFloatExpression.MUL)
        drawRect(0f, 0f, length, 100f)
      }
      .buffer()
  }

  private fun text(): String = output.toString(Charsets.UTF_8.name())

  private fun document(name: String): String {
    val resource = checkNotNull(javaClass.getResource("/documents/$name.rc"))
    return directory.resolve("$name.rc").apply { writeBytes(resource.readBytes()) }.toString()
  }
}
