package codes.ingram.rcli.app

import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.lib.EmbeddedViewport
import codes.ingram.rcli.lib.RcliPlayer
import com.github.ajalt.clikt.testing.test
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.PrintStream
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir

class PipedPlaybackTest {
  @TempDir lateinit var tempDir: Path

  private val clock = ManualRemoteClock(START_MILLIS)
  private val output = ByteArrayOutputStream()
  private val sleeps = mutableListOf<Long>()

  @Test
  fun playPipe_withoutAnimate_writesOneInlineFrameAndNoTerminalQueries() {
    val file = writeFixtureFile(tempDir, "card.rc", encodeRichSampleDocument("Piped"))

    val result = PlayCommand(pipeOutput = { output }).test("--pipe --cols 20 --rows 5 $file")

    assertThat(result.statusCode).isEqualTo(0)
    assertThat(text()).contains("Piped")
    assertThat(text().split("\r\n")).hasSize(6)
    assertThat(text()).endsWith("\r\n")
    // Only colors: no absolute positioning, alternate screen or capability probes.
    assertThat(ESCAPE.findAll(text()).map { it.value.last() }.toSet()).containsExactly('m')
  }

  @Test
  fun playPipe_kittyProfile_writesInlineKittyFrames() {
    val file = writeFixtureFile(tempDir, "card.rc", encodeRichSampleDocument("Piped"))

    PlayCommand(pipeOutput = { output }).test("--pipe --profile kitty --cols 20 --rows 5 $file")

    assertThat(text()).contains("\u001b_G")
    assertThat(ESCAPE.findAll(text()).map { it.value.last() }.toSet()).doesNotContain('H')
  }

  @Test
  fun playPipe_corruptDocument_failsWithoutDrawing() {
    val file = writeFixtureFile(tempDir, "bad.rc", byteArrayOf(1, 2, 3))

    val result = PlayCommand(pipeOutput = { output }).test("--pipe $file")

    assertThat(result.statusCode).isEqualTo(1)
    assertThat(result.stderr).contains("Failed to play")
    assertThat(output.size()).isEqualTo(0)
  }

  @Test
  fun playPipe_optionsThatDoNotApply_areUsageErrors() {
    val file = writeFixtureFile(tempDir, "card.rc", encodeRichSampleDocument())

    for (options in INVALID_OPTIONS) {
      val result = PlayCommand(pipeOutput = { output }).test("$options $file")

      assertThat(result.stderr).contains("--pipe")
      assertThat(result.statusCode).isEqualTo(1)
    }
    val negativeTime = PlayCommand(pipeOutput = { output }).test("--pipe --time-ms -1 $file")
    assertThat(negativeTime.statusCode).isNotEqualTo(0)
    assertThat(negativeTime.stderr).contains("--time-ms")
    assertThat(output.size()).isEqualTo(0)
  }

  @Test
  fun playPipe_timeMsOption_rendersDeterministicFrameAtTimestamp() {
    val file = writeFixtureFile(tempDir, "running.rc", encodeRunningTextDocument())
    fun renderAt(ms: Long): String {
      val buf = ByteArrayOutputStream()
      val res =
        PlayCommand(pipeOutput = { buf }).test("--pipe --cols 20 --rows 5 --time-ms $ms $file")
      assertThat(res.statusCode).isEqualTo(0)
      return buf.toString(Charsets.UTF_8)
    }

    val t0 = renderAt(0L)
    val t2500a = renderAt(2500L)
    val t2500b = renderAt(2500L)

    assertThat(t2500a).isEqualTo(t2500b)
    assertThat(t2500a).isNotEqualTo(t0)
  }

  @Test
  fun play_animatedDocument_redrawsInPlaceAtTheFrameRate() {
    playback(seconds = 2, fps = 4).play(encodeRunningTextDocument())

    assertThat(sleeps).isEqualTo(List(8) { 250L })
    assertThat(text().split("\r\n")).hasSize(ROWS + 1)
    assertThat(text()).containsMatch("\u001b\\[\\d+A")
  }

  @Test
  fun play_settledDocument_drawsOnceAndWakesOnlyToProbe() {
    playback(seconds = 3, fps = 10).play(encodeRichSampleDocument("Still"))

    assertThat(Regex("Still").findAll(text()).count()).isEqualTo(1)
    assertThat(sleeps).isEqualTo(List(3) { 1000L })
  }

  @Test
  fun play_documentChangesEachSecond_waitsForItsWakes() {
    playback(seconds = 3, fps = 10).play(encodeSecondsTextDocument())

    assertThat(Regex("\u001b\\[\\d+A").findAll(text()).count()).isAtLeast(2)
    assertThat(sleeps.sum()).isEqualTo(3000L)
    assertThat(sleeps).doesNotContain(100L)
  }

  @Test
  fun play_slowReader_sleepsOnlyForTheRemainder() {
    val slow =
      object : ByteArrayOutputStream() {
        override fun flush() = advance(100)
      }

    playback(seconds = 1, fps = 4, stream = slow).play(encodeRunningTextDocument())

    assertThat(sleeps[1]).isEqualTo(150L)
  }

  @Test
  fun play_readerGoes_stopsQuietly() {
    // The second document never changes, so only a probe can notice.
    for (document in listOf(encodeRunningTextDocument(), encodeRichSampleDocument())) {
      for (message in listOf("Broken pipe", "Connection reset by peer")) {
        sleeps.clear()

        playback(seconds = 60, stream = failingAfterFirstWrite(message)).play(document)

        assertThat(sleeps.sum()).isAtMost(1000L)
      }
    }
  }

  @Test
  fun play_writeFails_throwsIt() {
    val playback = playback(seconds = 60, stream = failingAfterFirstWrite("No space left"))

    val thrown = assertThrows<IOException> { playback.play(encodeRunningTextDocument()) }

    assertThat(thrown).hasMessageThat().isEqualTo("No space left")
  }

  @Test
  fun play_debugOutputWhileDrawing_isKeptOutOfStandardOutput() {
    val standardOutput = System.out
    val printed = ByteArrayOutputStream()
    val capture = PrintStream(printed, true)
    val chatty =
      object : ByteArrayOutputStream() {
        override fun flush() = println("debug")
      }
    System.setOut(capture)
    try {
      playback(stream = chatty).play(encodeRichSampleDocument())

      assertThat(System.out).isSameInstanceAs(capture)
    } finally {
      System.setOut(standardOutput)
    }
    assertThat(chatty.size()).isGreaterThan(0)
    assertThat(printed.toString()).isEmpty()
  }

  @Test
  fun play_playbackFails_endsTheLineBelowThePicture() {
    val playback = playback(seconds = 5) { error("interrupted") }

    assertThrows<IllegalStateException> { playback.play(encodeRunningTextDocument()) }

    assertThat(text()).endsWith("\r\n")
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
    InlineOutput(stuck).use { inline ->
      val writer = thread(isDaemon = true) { inline.write("picture") }
      writing.await()

      assertTimeoutPreemptively(Duration.ofSeconds(5)) {
        inline.interrupt()
        // Dropped at once, although the first write still holds the stream.
        inline.write("late")
      }

      release.countDown()
      writer.join()
    }
  }

  @Test
  fun main_terminatedWhilePiping_resetsTheTerminal() {
    val file = writeFixtureFile(tempDir, "running.rc", encodeRunningTextDocument())
    val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
    val command =
      listOf(java, "-cp", System.getProperty("java.class.path"), "codes.ingram.rcli.app.MainKt") +
        listOf("play", "--pipe", "--animate", "60", file.toString())
    val process = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    val drawn = ByteArrayOutputStream()
    drawn.write(process.inputStream.read())

    // Process.destroy would also close the pipe being read here.
    process.toHandle().destroy()
    process.inputStream.copyTo(drawn)

    assertThat(drawn.toString(Charsets.UTF_8)).endsWith("\u001b[0m\r\n")
  }

  private fun playback(
    seconds: Int = 0,
    fps: Int = 10,
    stream: OutputStream = output,
    sleep: (Long) -> Unit = ::sleep,
  ): PipedPlayback =
    PipedPlayback(
      player = RcliPlayer.standard(clock = clock),
      config =
        PipedPlaybackConfig(
          viewport = EmbeddedViewport.of(columns = 20, rows = ROWS, inlineMode = true),
          theme = TerminalTheme.DARK,
          seconds = seconds,
          fps = fps,
        ),
      stream = stream,
      clock = clock,
      sleepNanos = sleep,
    )

  private fun sleep(nanos: Long) {
    sleeps += nanos / 1_000_000
    advance(nanos / 1_000_000)
  }

  private fun advance(millis: Long) = clock.setMillis(clock.millis() + millis)

  private fun failingAfterFirstWrite(message: String): OutputStream =
    object : OutputStream() {
      private var writes = 0

      override fun write(b: Int) = throw IOException(message)

      override fun write(b: ByteArray, off: Int, len: Int) {
        if (++writes > 1) throw IOException(message)
      }
    }

  private fun text(): String = output.toString(Charsets.UTF_8)

  private companion object {
    /** 2025-01-01T00:00:00Z. */
    const val START_MILLIS = 1_735_689_600_000L
    const val ROWS = 5
    val INVALID_OPTIONS =
      listOf(
        "--pipe --inline",
        "--pipe --debug-hud",
        "--pipe --rows 1001",
        "--pipe --fps 10",
        "--pipe --animate 2 --time-ms 100",
        "--animate 2",
        "--cols 20",
        "--time-ms 100",
        "--rows 10",
      )
    val ESCAPE = Regex("\u001b\\[[0-9;:?<>=]*[@-~]")
  }
}
