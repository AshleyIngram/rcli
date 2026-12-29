package codes.ingram.rcli.app

import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.tty.TerminalCapabilities
import codes.ingram.rcli.tty.TerminalSize
import codes.ingram.rcli.tty.TestTerminalBackend
import com.github.ajalt.clikt.testing.test
import com.google.common.truth.Truth.assertThat
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class PlayAndDemoCommandTest {
  @TempDir lateinit var tempDir: Path

  private val standardCaps =
    TerminalCapabilities(ansiLevel = AnsiLevel.TRUECOLOR, kittyGraphics = false)

  private val kittyCaps =
    TerminalCapabilities(
      ansiLevel = AnsiLevel.TRUECOLOR,
      synchronizedOutput = true,
      kittyGraphics = true,
      kittyKeyboard = true,
    )

  @Test
  fun rootCommand_helpFlag_listsAllFiveSubcommands() {
    val result = createRcliCommand().test("--help")

    assertThat(result.statusCode).isEqualTo(0)
    assertThat(result.stdout).contains("inspect")
    assertThat(result.stdout).contains("render")
    assertThat(result.stdout).contains("play")
    assertThat(result.stdout).contains("stream")
    assertThat(result.stdout).contains("demo")
  }

  @Test
  fun play_ctrlQKey_rendersDocumentAndRestoresTerminalCleanly() {
    val docFile = writeFixtureFile(tempDir, "play.rc", encodeRichSampleDocument("Play Live"))
    val sentQuit = AtomicBoolean(false)
    val backend = TestTerminalBackend(initialSize = TerminalSize(40, 10))
    backend.onWrite = {
      if (!sentQuit.get() && backend.writtenText().contains("Play Live")) {
        if (sentQuit.compareAndSet(false, true)) {
          backend.pushInput(byteArrayOf(0x11)) // Ctrl+Q
        }
      }
    }

    val result =
      PlayCommand(backendProvider = { backend }, capabilitiesOverride = standardCaps)
        .test("$docFile --profile standard --fps 30 --theme dark")

    assertThat(result.statusCode).isEqualTo(0)
    assertThat(backend.writtenText()).contains("Play Live")
    assertThat(backend.writtenText()).contains("\u001b[?1049l")
    assertThat(backend.isRawMode).isFalse()
  }

  @Test
  fun play_ctrlDToggle_displaysDebugHudOverlayAndExitsOnCtrlQ() {
    val docFile = writeFixtureFile(tempDir, "hud.rc", encodeRichSampleDocument("Hud Test"))
    val sentToggle = AtomicBoolean(false)
    val sentQuit = AtomicBoolean(false)
    val backend = TestTerminalBackend(initialSize = TerminalSize(60, 10))
    backend.onWrite = {
      val text = backend.writtenText()
      if (!sentToggle.get() && text.contains("Hud Test")) {
        if (sentToggle.compareAndSet(false, true)) {
          backend.pushInput(byteArrayOf(0x04)) // Ctrl+D toggles HUD on
        }
      } else if (sentToggle.get() && !sentQuit.get() && text.contains("HUD[standard")) {
        if (sentQuit.compareAndSet(false, true)) {
          backend.pushInput(byteArrayOf(0x11)) // Ctrl+Q exits
        }
      }
    }

    val result =
      PlayCommand(backendProvider = { backend }, capabilitiesOverride = standardCaps)
        .test("$docFile --profile standard --inline --rows 8")

    assertThat(result.statusCode).isEqualTo(0)
    assertThat(backend.writtenText()).contains("HUD[standard")
    assertThat(backend.writtenText()).doesNotContain("\u001b[?1049h")
    assertThat(backend.isRawMode).isFalse()
  }

  @Test
  fun play_autoProfileWithKittyCapabilities_selectsKittyHybridProtocol() {
    val docFile = writeFixtureFile(tempDir, "kitty.rc", encodeRichSampleDocument("Kitty Auto"))
    val sentQuit = AtomicBoolean(false)
    val backend = TestTerminalBackend(initialSize = TerminalSize(40, 10))
    backend.onWrite = {
      if (!sentQuit.get() && backend.writtenText().contains("Kitty Auto")) {
        if (sentQuit.compareAndSet(false, true)) {
          backend.pushInput(byteArrayOf(0x11))
        }
      }
    }

    val result =
      PlayCommand(backendProvider = { backend }, capabilitiesOverride = kittyCaps)
        .test("$docFile --profile auto")

    assertThat(result.statusCode).isEqualTo(0)
    assertThat(backend.writtenText()).contains("\u001b_G")
    assertThat(backend.isRawMode).isFalse()
  }

  @Test
  fun play_missingOrCorruptFileOrInvalidFlags_exitsNonZero() {
    val missing = tempDir.resolve("missing.rc")
    val corrupt = writeFixtureFile(tempDir, "bad.rc", byteArrayOf(0x01, 0x02, 0x03))
    val valid = writeFixtureFile(tempDir, "ok.rc", encodeRichSampleDocument())
    val backend = TestTerminalBackend(initialSize = TerminalSize(40, 10))

    val missingRes = PlayCommand(backendProvider = { backend }).test("$missing")
    val corruptRes =
      PlayCommand(backendProvider = { backend }, capabilitiesOverride = standardCaps)
        .test("$corrupt")
    val badRows = PlayCommand(backendProvider = { backend }).test("$valid --rows 0")
    val badFps = PlayCommand(backendProvider = { backend }).test("$valid --fps 0")
    val badTheme = PlayCommand(backendProvider = { backend }).test("$valid --theme neon")

    assertThat(missingRes.statusCode).isNotEqualTo(0)
    assertThat(corruptRes.statusCode).isEqualTo(1)
    assertThat(corruptRes.stderr).contains("Failed to play")
    assertThat(badRows.statusCode).isNotEqualTo(0)
    assertThat(badFps.statusCode).isNotEqualTo(0)
    assertThat(badTheme.statusCode).isNotEqualTo(0)
    assertThat(backend.isRawMode).isFalse()
  }

  @Test
  fun demo_allThreeBuiltInDemos_renderAndExitCleanly() {
    val expectedTitles =
      mapOf(
        "dashboard" to "RCLI Live Dashboard",
        "form" to "RCLI Interactive Form",
        "chart" to "RCLI Animated Chart",
      )

    for ((name, title) in expectedTitles) {
      val sentQuit = AtomicBoolean(false)
      val backend = TestTerminalBackend(initialSize = TerminalSize(50, 12))
      backend.onWrite = {
        if (!sentQuit.get() && backend.writtenText().contains(title)) {
          if (sentQuit.compareAndSet(false, true)) {
            backend.pushInput(byteArrayOf(0x11))
          }
        }
      }

      val result =
        DemoCommand(backendProvider = { backend }, capabilitiesOverride = standardCaps)
          .test("$name --profile standard --theme dark --inline")

      assertThat(result.statusCode).isEqualTo(0)
      assertThat(backend.writtenText()).contains(title)
      assertThat(backend.isRawMode).isFalse()
    }
  }

  @Test
  fun demo_unknownDemoName_exitsNonZeroWithUsageError() {
    val backend = TestTerminalBackend(initialSize = TerminalSize(40, 10))

    val result =
      DemoCommand(backendProvider = { backend }, capabilitiesOverride = standardCaps)
        .test("nonexistent")

    assertThat(result.statusCode).isNotEqualTo(0)
    assertThat(result.stderr).contains("nonexistent")
  }
}
