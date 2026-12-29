package codes.ingram.rcli.demos

import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.ansi.emit.StandardFrameEmitter
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.demos.catalog.DemoCatalog
import codes.ingram.rcli.kitty.KittyFrameEmitter
import codes.ingram.rcli.kitty.KittyTerminalProfile
import codes.ingram.rcli.lib.RcliTerminalAppConfig
import codes.ingram.rcli.tty.FrameScheduler
import codes.ingram.rcli.tty.TerminalCapabilities
import codes.ingram.rcli.tty.TerminalProtocolOptions
import codes.ingram.rcli.tty.TerminalSessionMode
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

class DemosKittyProfileTest {

  @Test
  fun rendererFactory_autoModeWithKittyCapabilities_selectsKittyProfileAndMatchedEmitter() {
    val caps = fullKittyCapabilities()
    val factory = DemosProfileSupport.rendererFactory(DemosProfileMode.AUTO)

    val fullscreen = factory.create(caps, TerminalSessionMode.Fullscreen)
    assertThat(fullscreen.profile).isInstanceOf(KittyTerminalProfile::class.java)
    val kittyProfile = fullscreen.profile as KittyTerminalProfile
    assertThat(kittyProfile.ansiLevel).isEqualTo(AnsiLevel.TRUECOLOR)
    assertThat(kittyProfile.variableTextSizing).isTrue()
    assertThat(kittyProfile.allowFractionalTextSizing).isTrue()
    assertThat(kittyProfile.synchronizedOutput).isTrue()
    assertThat(kittyProfile.extendedUnderlines).isTrue()
    assertThat(kittyProfile.themeEvents).isTrue()
    assertThat(kittyProfile.extendedKeyboard).isTrue()

    assertThat(fullscreen.emitter).isInstanceOf(KittyFrameEmitter::class.java)
    val emitterConfig = (fullscreen.emitter as KittyFrameEmitter).config
    assertThat(emitterConfig.inlineMode).isFalse()
    assertThat(emitterConfig.originCol).isEqualTo(0)
    assertThat(emitterConfig.synchronizedOutput).isTrue()
    assertThat(emitterConfig.variableTextSizing).isTrue()
    assertThat(emitterConfig.allowFractionalTextSizing).isTrue()
    assertThat(fullscreen.targetFps).isEqualTo(FrameScheduler.DEFAULT_KITTY_FPS)

    val inline = factory.create(caps, TerminalSessionMode.Inline(rows = 12, originCol = 4))
    val inlineConfig = (inline.emitter as KittyFrameEmitter).config
    assertThat(inlineConfig.inlineMode).isTrue()
    assertThat(inlineConfig.originCol).isEqualTo(4)
  }

  @Test
  fun rendererFactory_autoModeWithoutKittyCapabilities_fallsBackToStandardRenderer() {
    val caps =
      TerminalCapabilities(
        ansiLevel = AnsiLevel.ANSI256,
        kittyGraphics = false,
        synchronizedOutput = true,
      )
    val renderer =
      DemosProfileSupport.rendererFactory(DemosProfileMode.AUTO)
        .create(caps, TerminalSessionMode.Fullscreen)

    assertThat(renderer.profile).isEqualTo(StandardTerminalProfile(ansiLevel = AnsiLevel.ANSI256))
    assertThat(renderer.emitter).isInstanceOf(StandardFrameEmitter::class.java)
    assertThat(renderer.targetFps).isEqualTo(FrameScheduler.DEFAULT_STANDARD_FPS)
  }

  @Test
  fun rendererFactory_explicitStandardAndKittyModes_overrideCapabilityDetection() {
    val kittyCaps = fullKittyCapabilities()
    val forcedStandard =
      DemosProfileSupport.rendererFactory(DemosProfileMode.STANDARD)
        .create(kittyCaps, TerminalSessionMode.Fullscreen)
    assertThat(forcedStandard.profile).isInstanceOf(StandardTerminalProfile::class.java)
    assertThat(forcedStandard.emitter).isInstanceOf(StandardFrameEmitter::class.java)

    val plainCaps =
      TerminalCapabilities(
        ansiLevel = AnsiLevel.TRUECOLOR,
        kittyGraphics = false,
        synchronizedOutput = false,
        kittyKeyboard = false,
        themeEvents = false,
      )
    val forcedKitty =
      DemosProfileSupport.rendererFactory(DemosProfileMode.KITTY)
        .create(plainCaps, TerminalSessionMode.Fullscreen)
    val profile = forcedKitty.profile as KittyTerminalProfile
    assertThat(profile.id).isEqualTo(KittyTerminalProfile.PROFILE_ID)
    assertThat(profile.variableTextSizing).isFalse()
    assertThat(profile.allowFractionalTextSizing).isFalse()
    assertThat(profile.synchronizedOutput).isFalse()
    assertThat(profile.extendedKeyboard).isFalse()
    assertThat(profile.themeEvents).isFalse()
    assertThat(forcedKitty.emitter).isInstanceOf(KittyFrameEmitter::class.java)
  }

  @Test
  fun toggledRenderer_standardAndKittyProfiles_alternatesBetweenProfiles() {
    val caps = fullKittyCapabilities()
    val toKitty =
      DemosProfileSupport.toggledRenderer(
        currentProfile = StandardTerminalProfile(),
        capabilities = caps,
      )
    assertThat(toKitty.profile).isInstanceOf(KittyTerminalProfile::class.java)
    assertThat(toKitty.emitter).isInstanceOf(KittyFrameEmitter::class.java)
    assertThat(DemosProfileSupport.isKittyProfile(toKitty.profile)).isTrue()

    val toStandard =
      DemosProfileSupport.toggledRenderer(currentProfile = toKitty.profile, capabilities = caps)
    assertThat(toStandard.profile).isInstanceOf(StandardTerminalProfile::class.java)
    assertThat(toStandard.emitter).isInstanceOf(StandardFrameEmitter::class.java)
    assertThat(DemosProfileSupport.isKittyProfile(toStandard.profile)).isFalse()
  }

  @Test
  fun run_autoProfileWithKittyCapabilities_autoDetectsKittyAndEmitsGraphicsAndSyncOutput() =
    runTimed {
      val backend = TestTerminalBackend(initialSize = TerminalSize(80, 24))
      var sawApcG = false
      var sawSyncOutput = false
      val steps =
        listOf(
          ScriptStep({ raw, _ -> raw.contains(KITTY_APC_G) }, "\u001B"),
          ScriptStep({ _, plain -> plain.contains("rcli Demos > Canvas, Paths & Charts") }, "q"),
        )
      val completed =
        attachScript(backend, steps) { raw, _ ->
          if (raw.contains(KITTY_APC_G)) sawApcG = true
          if (raw.contains(SYNC_OUTPUT_BEGIN) && raw.contains(SYNC_OUTPUT_END)) {
            sawSyncOutput = true
          }
        }

      val exitCode =
        createRunner(backend, fullKittyCapabilities())
          .run(arrayOf("--demo", "canvas-pie-and-rings"))

      assertThat(exitCode).isEqualTo(DemosRunner.EXIT_OK)
      assertThat(completed.get()).isEqualTo(steps.size)
      assertThat(sawApcG).isTrue()
      assertThat(sawSyncOutput).isTrue()
      assertThat(backend.writtenText()).contains(KITTY_CLEAR_GRAPHICS)
      assertTerminalRestored(backend)
    }

  @Test
  fun run_autoProfileWithoutKittyCapabilities_staysInStandardWithZeroKittyGraphics() = runTimed {
    val backend = TestTerminalBackend(initialSize = TerminalSize(80, 24))
    val steps =
      listOf(
        ScriptStep({ _, plain -> plain.contains("Pie Chart & Rings") }, "\u001B"),
        ScriptStep({ _, plain -> plain.contains("rcli Demos > Canvas, Paths & Charts") }, "q"),
      )
    val completed = attachScript(backend, steps)

    val exitCode =
      createRunner(backend, standardCapabilities()).run(arrayOf("--demo", "canvas-pie-and-rings"))

    assertThat(exitCode).isEqualTo(DemosRunner.EXIT_OK)
    assertThat(completed.get()).isEqualTo(steps.size)
    assertThat(backend.writtenText()).doesNotContain(KITTY_APC_G)
    assertTerminalRestored(backend)
  }

  @Test
  fun run_explicitStandardProfileOnKittyCapabilities_staysInStandardWithZeroKittyGraphics() =
    runTimed {
      val backend = TestTerminalBackend(initialSize = TerminalSize(80, 24))
      val steps =
        listOf(
          ScriptStep({ _, plain -> plain.contains("Pie Chart & Rings") }, "\u001B"),
          ScriptStep({ _, plain -> plain.contains("rcli Demos > Canvas, Paths & Charts") }, "q"),
        )
      val completed = attachScript(backend, steps)

      val exitCode =
        createRunner(backend, fullKittyCapabilities())
          .run(arrayOf("--demo", "canvas-pie-and-rings", "--profile", "standard"))

      assertThat(exitCode).isEqualTo(DemosRunner.EXIT_OK)
      assertThat(completed.get()).isEqualTo(steps.size)
      assertThat(backend.writtenText()).doesNotContain(KITTY_APC_G)
      assertTerminalRestored(backend)
    }

  @Test
  fun run_explicitKittyProfileOnNonKittyCapabilities_forcesKittyGraphicsEmission() = runTimed {
    val backend = TestTerminalBackend(initialSize = TerminalSize(80, 24))
    val steps =
      listOf(
        ScriptStep({ raw, _ -> raw.contains(KITTY_APC_G) }, "\u001B"),
        ScriptStep({ _, plain -> plain.contains("rcli Demos > Bitmaps & Color") }, "q"),
      )
    val completed = attachScript(backend, steps)

    val exitCode =
      createRunner(backend, standardCapabilities())
        .run(arrayOf("--demo=bitmaps-gradients-and-color", "--profile=kitty"))

    assertThat(exitCode).isEqualTo(DemosRunner.EXIT_OK)
    assertThat(completed.get()).isEqualTo(steps.size)
    assertThat(backend.writtenText()).contains(KITTY_APC_G)
    assertThat(backend.writtenText()).contains("\u001B_Ga=T,")
    assertTerminalRestored(backend)
  }

  @Test
  fun run_liveProfileToggleKey_switchesStandardToKittyAndBackInDemoAndMenu() = runTimed {
    val backend = TestTerminalBackend(initialSize = TerminalSize(80, 24))
    var apcGBeforeToggle = false
    val steps =
      listOf(
        // 0: Starts in Standard on vector demo -> press 'p' to switch live to Kitty.
        ScriptStep({ _, plain -> plain.contains("Pie Chart & Rings") }, "p"),
        // 1: Kitty renders APC G graphics -> press 'P' to switch live back to Standard.
        ScriptStep({ raw, _ -> raw.contains(KITTY_APC_G) }, "P"),
        // 2: Leaving Kitty emits graphics clear -> press Esc to return to category menu.
        ScriptStep({ raw, _ -> raw.contains(KITTY_CLEAR_GRAPHICS) }, "\u001B"),
        // 3: In menu (Standard), press 'p' to toggle to Kitty in menu too.
        ScriptStep({ _, plain -> plain.contains("rcli Demos > Canvas, Paths & Charts") }, "p"),
        // 4: Kitty menu emits synchronized output frame -> press 'q' to exit cleanly.
        ScriptStep({ raw, _ -> raw.contains(SYNC_OUTPUT_BEGIN) }, "q"),
      )
    val completed = attachScript(backend, steps)
    val wrappedOnWrite = backend.onWrite
    backend.onWrite = { bytes ->
      val raw = bytes.toString(StandardCharsets.UTF_8)
      if (completed.get() == 0 && raw.contains(KITTY_APC_G)) apcGBeforeToggle = true
      wrappedOnWrite?.invoke(bytes)
    }

    val exitCode =
      createRunner(backend, fullKittyCapabilities())
        .run(arrayOf("--demo", "canvas-pie-and-rings", "--profile", "standard"))

    assertThat(exitCode).isEqualTo(DemosRunner.EXIT_OK)
    assertThat(apcGBeforeToggle).isFalse()
    assertThat(completed.get()).isEqualTo(steps.size)
    assertThat(backend.writtenText()).contains(KITTY_APC_G)
    assertThat(backend.writtenText()).contains(KITTY_CLEAR_GRAPHICS)
    assertTerminalRestored(backend)
  }

  @Test
  fun run_modifiedProfileKeysAndActiveTextInput_doNotToggleProfile() = runTimed {
    // Negative control 1: Ctrl+P and Alt+P must NOT toggle profile in a demo.
    val demoBackend = TestTerminalBackend(initialSize = TerminalSize(80, 24))
    val demoSteps =
      listOf(
        ScriptStep({ _, plain -> plain.contains("Pie Chart & Rings") }, "\u0010\u001Bp\u0011"),
      )
    val demoCompleted = attachScript(demoBackend, demoSteps)

    val demoExit =
      createRunner(demoBackend, standardCapabilities())
        .run(arrayOf("--demo", "canvas-pie-and-rings", "--profile", "standard"))

    assertThat(demoExit).isEqualTo(DemosRunner.EXIT_OK)
    assertThat(demoCompleted.get()).isEqualTo(demoSteps.size)
    assertThat(demoBackend.writtenText()).doesNotContain(KITTY_APC_G)
    assertTerminalRestored(demoBackend)

    // Negative control 2: 'p' while TextInputLayout is active types 'p' and does NOT toggle.
    val textBackend = TestTerminalBackend(initialSize = TerminalSize(80, 24))
    val demoBytes = DemoCatalog.default.findDemoById("interactivity-text-input")!!.buildDocument()
    val (hintCol, hintRow) =
      checkNotNull(
        renderDemo(demoBytes, TerminalMetrics(80, 24), TerminalTheme.DARK)
          .frame
          .grid
          .findTextPosition("Type text..."),
      )
    val textSteps =
      listOf(
        ScriptStep(
          { _, plain -> plain.contains("Type text...") },
          sgrClick(col = hintCol + 1, row = hintRow + 1) + "p",
        ),
        ScriptStep(
          { _, plain -> plain.contains("p") && !plain.contains("Type text...") },
          "\u0011",
        ),
      )
    val textCompleted = attachScript(textBackend, textSteps)

    val textExit =
      createRunner(textBackend, fullKittyCapabilities())
        .run(arrayOf("--demo=interactivity-text-input", "--profile=standard"))

    assertThat(textExit).isEqualTo(DemosRunner.EXIT_OK)
    assertThat(textCompleted.get()).isEqualTo(textSteps.size)
    assertThat(textBackend.writtenText()).doesNotContain(KITTY_APC_G)
    assertTerminalRestored(textBackend)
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
    capabilities: TerminalCapabilities,
  ): DemosRunner =
    DemosRunner(
      catalog = DemoCatalog.default,
      backend = backend,
      baseConfig =
        RcliTerminalAppConfig(
          capabilities = capabilities,
          protocol =
            TerminalProtocolOptions(
              probeCapabilities = false,
              escapeTimeoutMs = 10L,
              idlePollTimeoutMs = 10L,
            ),
        ),
      clock = DemoTestClock(),
      out = PrintStream(ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
      err = PrintStream(ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
    )

  private fun fullKittyCapabilities(): TerminalCapabilities =
    TerminalCapabilities(
      ansiLevel = AnsiLevel.TRUECOLOR,
      synchronizedOutput = true,
      themeEvents = true,
      kittyGraphics = true,
      kittyKeyboard = true,
      kittyTextSizingScale = true,
      kittyTextSizingWidth = true,
      theme = TerminalTheme.DARK,
    )

  private fun standardCapabilities(): TerminalCapabilities =
    TerminalCapabilities(
      ansiLevel = AnsiLevel.TRUECOLOR,
      synchronizedOutput = false,
      kittyGraphics = false,
      theme = TerminalTheme.DARK,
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
    private const val KITTY_APC_G: String = "\u001B_G"
    private const val KITTY_CLEAR_GRAPHICS: String = "\u001B_Ga=d,d=A,q=2\u001B\\"
    private const val SYNC_OUTPUT_BEGIN: String = "\u001B[?2026h"
    private const val SYNC_OUTPUT_END: String = "\u001B[?2026l"
  }
}
