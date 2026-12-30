package codes.ingram.rcli.demos

import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.demos.catalog.DemoCatalog
import codes.ingram.rcli.demos.menu.DemoMenuDocumentBuilder
import codes.ingram.rcli.lib.RcliTerminalAppConfig
import codes.ingram.rcli.tty.TerminalCapabilities
import codes.ingram.rcli.tty.TerminalProtocolOptions
import codes.ingram.rcli.tty.TerminalSize
import codes.ingram.rcli.tty.TestTerminalBackend
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test

class DemosRunnerTest {

  @Test
  fun run_helpFlag_printsUsageAndReturnsZeroWithoutTouchingBackend() = runTimed {
    val backend = TestTerminalBackend(initialSize = TerminalSize(80, 24))
    val outBuf = ByteArrayOutputStream()
    val errBuf = ByteArrayOutputStream()
    val runner = createRunner(backend, outBuf, errBuf)

    val exitCode = runner.run(arrayOf("--help"))

    assertThat(exitCode).isEqualTo(DemosRunner.EXIT_OK)
    assertThat(outBuf.toString(StandardCharsets.UTF_8)).contains("Usage: rcli-demos")
    assertThat(outBuf.toString(StandardCharsets.UTF_8)).contains("--demo <id>")
    assertThat(outBuf.toString(StandardCharsets.UTF_8)).contains("--theme <light|dark>")
    assertThat(outBuf.toString(StandardCharsets.UTF_8)).contains("--profile <auto|standard|kitty>")
    assertThat(outBuf.toString(StandardCharsets.UTF_8)).contains("-l, --list")
    assertThat(outBuf.toString(StandardCharsets.UTF_8))
      .contains("Toggle Standard/Kitty profile live")
    assertThat(errBuf.toString(StandardCharsets.UTF_8)).isEmpty()
    assertThat(backend.rawModeTransitions).isEqualTo(0)
    assertThat(backend.writtenText()).isEmpty()
  }

  @Test
  fun run_listFlag_printsAllCategoriesAndDemosWithoutTouchingBackend() = runTimed {
    val backend = TestTerminalBackend(initialSize = TerminalSize(80, 24))
    val outBuf = ByteArrayOutputStream()
    val errBuf = ByteArrayOutputStream()
    val runner = createRunner(backend, outBuf, errBuf)

    val exitCode = runner.run(arrayOf("--list"))

    assertThat(exitCode).isEqualTo(DemosRunner.EXIT_OK)
    val listing = outBuf.toString(StandardCharsets.UTF_8)
    assertThat(listing).contains("Available demos (${DemoCatalog.default.allDemos().size}):")
    for (category in DemoCatalog.default.allCategories()) {
      if (category.id == DemoCatalog.ROOT_ID) continue
      assertThat(listing)
        .contains("${category.id} — ${category.title} [category, ${category.totalDemoCount}]")
    }
    for (demo in DemoCatalog.default.allDemos()) {
      assertThat(listing).contains("    ${demo.id} — ${demo.title}")
    }
    assertThat(errBuf.toString(StandardCharsets.UTF_8)).isEmpty()
    assertThat(backend.rawModeTransitions).isEqualTo(0)
    assertThat(backend.writtenText()).isEmpty()

    // Negative control: --help takes precedence over --list and suppresses the catalog listing.
    outBuf.reset()
    assertThat(runner.run(arrayOf("--list", "--help"))).isEqualTo(DemosRunner.EXIT_OK)
    val helpOut = outBuf.toString(StandardCharsets.UTF_8)
    assertThat(helpOut).contains("Usage: rcli-demos")
    assertThat(helpOut).doesNotContain("Available demos")
    assertThat(backend.rawModeTransitions).isEqualTo(0)
  }

  @Test
  fun run_invalidArgsOrUnknownDemoId_writesErrorAndReturnsUsageCodeWithoutStartingSession() =
    runTimed {
      val backend = TestTerminalBackend(initialSize = TerminalSize(80, 24))
      val outBuf = ByteArrayOutputStream()
      val errBuf = ByteArrayOutputStream()
      val runner = createRunner(backend, outBuf, errBuf)

      val unknownFlagExit = runner.run(arrayOf("--bogus"))
      assertThat(unknownFlagExit).isEqualTo(DemosRunner.EXIT_USAGE)
      assertThat(errBuf.toString(StandardCharsets.UTF_8)).contains("Unknown option: --bogus")
      assertThat(errBuf.toString(StandardCharsets.UTF_8)).contains("--help")
      assertThat(backend.rawModeTransitions).isEqualTo(0)

      errBuf.reset()
      val unknownDemoExit = runner.run(arrayOf("--demo", "does-not-exist"))
      assertThat(unknownDemoExit).isEqualTo(DemosRunner.EXIT_USAGE)
      val errText = errBuf.toString(StandardCharsets.UTF_8)
      assertThat(errText).contains("Unknown demo or category ID 'does-not-exist'")
      assertThat(errText).contains("layouts")
      assertThat(errText).contains("--list")
      assertThat(errText).contains("--help")
      assertThat(outBuf.toString(StandardCharsets.UTF_8)).isEmpty()
      assertThat(backend.rawModeTransitions).isEqualTo(0)
    }

  @Test
  fun run_menuNavigationDemoEscapeThemeToggleAndQuit_completesAndRestoresTerminal() = runTimed {
    val backend = TestTerminalBackend(initialSize = TerminalSize(80, 24))
    var sawDarkCanvas = false
    var sawLightCanvas = false
    val steps =
      listOf(
        ScriptStep({ _, plain -> plain.contains("▶ Layouts & Modifiers") }, "\u001B[B"),
        ScriptStep({ _, plain -> plain.contains("▶ Text & Typography") }, "\r"),
        ScriptStep({ _, plain -> plain.contains(" > Text & Typography") }, "\r"),
        // Negative control: 'q' inside a fullscreen demo must NOT quit; Esc returns to menu.
        ScriptStep(
          { _, plain -> plain.contains("Wrapping & Ellipsis") && !plain.contains("[DEMO]") },
          "q\u001B",
        ),
        ScriptStep({ _, plain -> plain.contains("rcli Demos > Text & Typography") }, "t"),
        ScriptStep({ raw, _ -> raw.contains(LIGHT_CANVAS_ANSI) }, "q"),
      )
    val completed =
      attachScript(backend, steps) { raw, _ ->
        if (raw.contains(DARK_CANVAS_ANSI)) sawDarkCanvas = true
        if (raw.contains(LIGHT_CANVAS_ANSI)) sawLightCanvas = true
      }

    val exitCode = createRunner(backend).run(emptyArray())

    assertThat(exitCode).isEqualTo(DemosRunner.EXIT_OK)
    assertThat(completed.get()).isEqualTo(steps.size)
    assertThat(sawDarkCanvas).isTrue()
    assertThat(sawLightCanvas).isTrue()
    assertTerminalRestored(backend)
  }

  @Test
  fun run_directDemoLaunch_opensDemoEscapesToParentMenuAndQuitsOnCtrlQ() = runTimed {
    val backend = TestTerminalBackend(initialSize = TerminalSize(80, 24))
    val steps =
      listOf(
        ScriptStep({ _, plain -> plain.contains("Counter Buttons") }, "\u001B"),
        ScriptStep({ _, plain -> plain.contains("rcli Demos > Interactivity & Forms") }, "\u0011"),
      )
    val completed = attachScript(backend, steps)

    val exitCode = createRunner(backend).run(arrayOf("--demo", "interactivity-counter-buttons"))

    assertThat(exitCode).isEqualTo(DemosRunner.EXIT_OK)
    assertThat(completed.get()).isEqualTo(steps.size)
    assertTerminalRestored(backend)
  }

  @Test
  fun run_explicitLightThemeAndToggleKey_startsLightTogglesDarkAndBackToLight() = runTimed {
    val backend = TestTerminalBackend(initialSize = TerminalSize(80, 24))
    var sawDarkBeforeToggle = false
    val steps =
      listOf(
        ScriptStep({ raw, _ -> raw.contains(LIGHT_CANVAS_ANSI) }, "t"),
        ScriptStep({ raw, _ -> raw.contains(DARK_CANVAS_ANSI) }, "T"),
        ScriptStep({ raw, _ -> raw.contains(LIGHT_CANVAS_ANSI) }, "q"),
      )
    val completed =
      attachScript(backend, steps) { raw, _ ->
        if (raw.contains(DARK_CANVAS_ANSI)) sawDarkBeforeToggle = true
      }
    // Check that before step 0 completes, dark canvas never appeared.
    var darkAtStart = false
    val wrappedOnWrite = backend.onWrite
    backend.onWrite = { bytes ->
      val raw = bytes.toString(StandardCharsets.UTF_8)
      if (completed.get() == 0 && raw.contains(DARK_CANVAS_ANSI)) darkAtStart = true
      wrappedOnWrite?.invoke(bytes)
    }

    val exitCode = createRunner(backend).run(arrayOf("--theme", "light"))

    assertThat(exitCode).isEqualTo(DemosRunner.EXIT_OK)
    assertThat(darkAtStart).isFalse()
    assertThat(sawDarkBeforeToggle).isTrue()
    assertThat(completed.get()).isEqualTo(steps.size)
    assertTerminalRestored(backend)
  }

  @Test
  fun run_mouseClicksOnMenuRowBackAndQuit_navigatesAndExitsViaHostActions() = runTimed {
    val backend = TestTerminalBackend(initialSize = TerminalSize(80, 24))
    val steps =
      listOf(
        // SGR 1006 left-click on 1-based (col=10, row=3) -> first menu row (Layouts).
        ScriptStep(
          { _, plain -> plain.contains("▶ Layouts & Modifiers") },
          sgrClick(col = 10, row = 3),
        ),
        // Footer row 24 on 80x24: [ Back ] sits left of [ Quit ] (cols ~63..70).
        ScriptStep(
          { _, plain ->
            plain.contains("rcli Demos > Layouts & Modifiers") && plain.contains("[ Back ]")
          },
          sgrClick(col = 65, row = 24),
        ),
        // Footer row 24 on 80x24: [ Quit ] sits at cols ~72..79.
        ScriptStep(
          { _, plain -> plain.contains("▶ Layouts & Modifiers") && !plain.contains("[ Back ]") },
          sgrClick(col = 75, row = 24),
        ),
      )
    val completed = attachScript(backend, steps)

    val exitCode = createRunner(backend).run(emptyArray())

    assertThat(exitCode).isEqualTo(DemosRunner.EXIT_OK)
    assertThat(completed.get()).isEqualTo(steps.size)
    assertTerminalRestored(backend)
  }

  @Test
  fun run_textInputDemoActive_forwardsThemeKeyAndCtrlQQuitsImmediately() = runTimed {
    val backend = TestTerminalBackend(initialSize = TerminalSize(80, 24))
    val demoBytes = DemoCatalog.default.findDemoById("interactivity-text-input")!!.buildDocument()
    val (hintCol, hintRow) =
      checkNotNull(
        renderDemo(
            demoBytes,
            codes.ingram.rcli.core.surface.TerminalMetrics(80, 24),
            TerminalTheme.DARK,
          )
          .frame
          .grid
          .findTextPosition("Type text..."),
      )
    var sawLightCanvas = false
    var returnedToMenu = false
    val steps =
      listOf(
        // Click input box to activate TextInputLayout, then type 't'.
        // 't' must be typed into the input rather than toggling theme.
        ScriptStep(
          { _, plain -> plain.contains("Type text...") },
          sgrClick(col = hintCol + 1, row = hintRow + 1) + "t",
        ),
        // Once 't' renders in the diff frame, Ctrl+Q must still quit even while text input active.
        ScriptStep(
          { _, plain -> plain.contains("t") && !plain.contains("Type text...") },
          "\u0011",
        ),
      )
    val completed =
      attachScript(backend, steps) { raw, plain ->
        if (raw.contains(LIGHT_CANVAS_ANSI)) sawLightCanvas = true
        if (plain.contains("rcli Demos > Interactivity & Forms")) returnedToMenu = true
      }

    val exitCode =
      createRunner(backend).run(arrayOf("--demo=interactivity-text-input", "--theme=dark"))

    assertThat(exitCode).isEqualTo(DemosRunner.EXIT_OK)
    assertThat(completed.get()).isEqualTo(steps.size)
    assertThat(sawLightCanvas).isFalse()
    assertThat(returnedToMenu).isFalse()
    assertTerminalRestored(backend)
  }

  private data class ScriptStep(
    val matches: (raw: String, plain: String) -> Boolean,
    val input: String,
  )

  private fun attachScript(
    backend: TestTerminalBackend,
    steps: List<ScriptStep>,
    observer: (raw: String, plain: String) -> Unit = { _, _ -> },
  ): AtomicInteger {
    val stage = AtomicInteger(0)
    backend.onWrite = { bytes ->
      val raw = bytes.toString(StandardCharsets.UTF_8)
      val plain = stripAnsi(raw)
      observer(raw, plain)
      val index = stage.get()
      if (index < steps.size && steps[index].matches(raw, plain)) {
        if (stage.compareAndSet(index, index + 1)) {
          backend.pushInput(steps[index].input)
        }
      }
    }
    return stage
  }

  private fun createRunner(
    backend: TestTerminalBackend,
    outBuf: ByteArrayOutputStream = ByteArrayOutputStream(),
    errBuf: ByteArrayOutputStream = ByteArrayOutputStream(),
  ): DemosRunner =
    DemosRunner(
      catalog = DemoCatalog.default,
      backend = backend,
      baseConfig =
        RcliTerminalAppConfig(
          capabilities =
            TerminalCapabilities(
              ansiLevel = AnsiLevel.TRUECOLOR,
              theme = TerminalTheme.DARK,
            ),
          protocol =
            TerminalProtocolOptions(
              probeCapabilities = false,
              escapeTimeoutMs = 10L,
              idlePollTimeoutMs = 10L,
            ),
        ),
      clock = DemoTestClock(),
      out = PrintStream(outBuf, true, StandardCharsets.UTF_8),
      err = PrintStream(errBuf, true, StandardCharsets.UTF_8),
    )

  private fun assertTerminalRestored(backend: TestTerminalBackend) {
    val output = backend.writtenText()
    assertThat(output).contains("\u001B[?1049h")
    assertThat(output).contains("\u001B[0m\u001B[?25h\u001B[?1049l")
    assertThat(backend.isRawMode).isFalse()
    assertThat(backend.rawModeTransitions).isEqualTo(2)
    assertThat(backend.isClosed).isFalse()
  }

  private fun sgrClick(col: Int, row: Int): String = "\u001B[<0;$col;${row}M\u001B[<0;$col;${row}m"

  private fun stripAnsi(text: String): String = ANSI_REGEX.replace(text, "")

  private fun runTimed(block: suspend () -> Unit) = runBlocking { withTimeout(10_000L) { block() } }

  companion object {
    private val ANSI_REGEX = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")
    private val DARK_CANVAS_ANSI = bgRgbAnsi(DemoMenuDocumentBuilder.DARK_CANVAS_BG)
    private val LIGHT_CANVAS_ANSI = bgRgbAnsi(DemoMenuDocumentBuilder.LIGHT_CANVAS_BG)

    private fun bgRgbAnsi(argb: Int): String {
      val r = (argb ushr 16) and 0xFF
      val g = (argb ushr 8) and 0xFF
      val b = argb and 0xFF
      return "48;2;$r;$g;$b"
    }
  }
}
