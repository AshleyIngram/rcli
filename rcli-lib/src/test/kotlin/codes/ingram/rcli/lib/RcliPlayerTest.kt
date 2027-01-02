package codes.ingram.rcli.lib

import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.operations.layout.ContainerEnd
import androidx.compose.remote.core.operations.layout.RootLayoutComponent
import androidx.compose.remote.core.operations.layout.managers.BoxLayout
import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.ansi.emit.StandardFrameEmitter
import codes.ingram.rcli.core.context.BitmapLoader
import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class RcliPlayerTest {
  @Test
  fun standard_defaultAndAnsi16Config_alignsProfileAndDisablesExtendedUnderlines() {
    val defaultPlayer = RcliPlayer.standard()
    assertThat(defaultPlayer.profile).isInstanceOf(StandardTerminalProfile::class.java)
    assertThat(defaultPlayer.profile.id).isEqualTo(StandardTerminalProfile.PROFILE_ID)
    assertThat(defaultPlayer.profile.capabilities.ansiLevel).isEqualTo(AnsiLevel.TRUECOLOR)
    assertThat(defaultPlayer.profile.capabilities.extendedUnderlines).isFalse()

    val defaultViewport = EmbeddedViewport.of(columns = 20, rows = 4, originCol = 3, originRow = 2)
    val defaultEmitter = defaultPlayer.createEmitter(defaultViewport) as StandardFrameEmitter
    assertThat(defaultEmitter.ansiLevel).isEqualTo(AnsiLevel.TRUECOLOR)
    assertThat(defaultEmitter.originCol).isEqualTo(3)
    assertThat(defaultEmitter.originRow).isEqualTo(2)
    assertThat(defaultEmitter.inlineMode).isFalse()
    assertThat(defaultEmitter.extendedUnderlines).isFalse()

    val ansi16Player = RcliPlayer.standard(ansiLevel = AnsiLevel.ANSI16, useQuadrantCanvas = true)
    val ansi16Profile = ansi16Player.profile as StandardTerminalProfile
    assertThat(ansi16Profile.ansiLevel).isEqualTo(AnsiLevel.ANSI16)
    assertThat(ansi16Profile.useQuadrantCanvas).isTrue()
    val inlineViewport =
      EmbeddedViewport.of(columns = 20, rows = 4, originCol = 2, inlineMode = true)
    val inlineEmitter = ansi16Player.createEmitter(inlineViewport) as StandardFrameEmitter
    assertThat(inlineEmitter.ansiLevel).isEqualTo(AnsiLevel.ANSI16)
    assertThat(inlineEmitter.originCol).isEqualTo(2)
    assertThat(inlineEmitter.originRow).isEqualTo(0)
    assertThat(inlineEmitter.inlineMode).isTrue()
    assertThat(inlineEmitter.extendedUnderlines).isFalse()
  }

  @Test
  fun custom_injectedProfileAndEmitterFactory_routesWireEmissionThroughCustomFactory() {
    val profile = StandardTerminalProfile(ansiLevel = AnsiLevel.ANSI256)
    val createdEmitters = mutableListOf<RecordingFrameEmitter>()
    val player =
      RcliPlayer.custom(
        profile = profile,
        emitterFactory =
          FrameEmitterFactory { viewport ->
            RecordingFrameEmitter(viewport).also { createdEmitters.add(it) }
          },
      )

    assertThat(player.profile).isSameInstanceAs(profile)

    val viewport = EmbeddedViewport.of(columns = 16, rows = 3, originCol = 4, originRow = 1)
    val wire = player.renderToWire(encodeGreetingDocument("Custom"), viewport)

    assertThat(createdEmitters).hasSize(1)
    assertThat(createdEmitters.single().viewport).isEqualTo(viewport)
    assertThat(createdEmitters.single().emitFullCount).isEqualTo(1)
    assertThat(createdEmitters.single().closeCount).isEqualTo(1)
    assertThat(wire).contains("\u001b[2;5H")
    assertThat(wire).contains("Custom")
  }

  @Test
  fun inspect_uncompressedAndCompressedDocuments_returnsCompleteMetadataVariablesAndReport() {
    val player = RcliPlayer.standard()
    val rawBytes = encodeGreetingDocument(initialTitle = "InspectMe", description = "Summary card")
    val compressedBytes = encodeCompressedDocument(rawBytes)

    for (bytes in listOf(rawBytes, compressedBytes)) {
      val inspection = player.inspect(bytes)
      assertThat(inspection.apiLevel).isEqualTo(8)
      assertThat(inspection.width).isEqualTo(160)
      assertThat(inspection.height).isEqualTo(80)
      assertThat(inspection.contentDescription).isEqualTo("Summary card")
      assertThat(inspection.namedVariables.map { it.name to it.type })
        .containsExactly(
          "title" to NamedVariable.STRING_TYPE,
          "count" to NamedVariable.INT_TYPE,
          "scale" to NamedVariable.FLOAT_TYPE,
        )
      assertThat(inspection.compatibilityReport.profileId)
        .isEqualTo(StandardTerminalProfile.PROFILE_ID)
      assertThat(inspection.compatibilityReport.totalOperations)
        .isEqualTo(inspection.totalOperations)
      assertThat(inspection.compatibilityReport.diagnostics.map { it.opcode })
        .contains(Operations.DRAW_TEXT_RUN)
    }

    val compressedExperimental = encodeCompressedDocument(encodeInteractiveActionsDocument())
    val experimentalInspection = player.inspect(compressedExperimental)
    assertThat(experimentalInspection.apiLevel).isEqualTo(8)
    assertThat(experimentalInspection.compatibilityReport.diagnostics.map { it.opcode })
      .contains(Operations.CLICK_AREA)
  }

  @Test
  fun inspectLayout_layoutNonLayoutAndMalformedDocuments_returnsTreeEmptyOrThrows() {
    var bitmapLoaderCalls = 0
    val countingLoader = BitmapLoader { _, _, _, _, _ ->
      bitmapLoaderCalls++
      DecodedBitmap(1, 1, intArrayOf(0xFFFFFFFF.toInt()))
    }
    val player = RcliPlayer.standard(bitmapLoader = countingLoader)

    // Layout document: returns canonical Tier 2 layout tree measured at the requested viewport.
    val layoutBytes = encodeDocument { wb ->
      writeV8Header(wb, width = 200, height = 100)
      RootLayoutComponent.apply(wb, 1)
      BoxLayout.apply(wb, 2, 1, 0, 0)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
    }
    val tree = player.inspectLayout(layoutBytes, TerminalMetrics(columns = 20, rows = 5))
    assertThat(tree).contains("LAYOUT id=1 type=RootLayoutComponent")
    assertThat(tree).contains("LAYOUT id=2 type=BoxLayout")

    // Non-layout document: returns empty string and never invokes bitmapLoader.
    assertThat(player.inspectLayout(encodeBitmapDocument())).isEmpty()
    assertThat(bitmapLoaderCalls).isEqualTo(0)

    // Negative control: malformed bytes fail fast with IllegalArgumentException.
    assertFailsWith<IllegalArgumentException> { player.inspectLayout(ByteArray(0)) }
  }

  @Test
  fun inspectLayout_autoCloseablePaintContext_closesOnSuccessAndFailure() {
    val baseProfile = StandardTerminalProfile()
    var created = 0
    var closed = 0
    var failDuringDraw = false
    val profile =
      object : TerminalProfile by baseProfile {
        override fun createPaintContext(
          context: RemoteContext,
          metrics: TerminalMetrics,
          surface: TerminalSurfaceWriter,
        ): PaintContext {
          created++
          return AutoCloseablePaintContext(
            context = context,
            delegate = baseProfile.createPaintContext(context, metrics, surface),
            onClose = { closed++ },
            shouldFailDraw = { failDuringDraw },
          )
        }
      }
    val player = RcliPlayer.custom(profile, FrameEmitterFactory { RecordingFrameEmitter(it) })
    val doc = encodeGreetingDocument("CloseMe")

    // Success path closes the created PaintContext.
    player.inspectLayout(doc)
    assertThat(created).isGreaterThan(0)
    assertThat(closed).isEqualTo(created)

    // Failure path also closes the created PaintContext.
    failDuringDraw = true
    assertFailsWith<IllegalStateException> { player.inspectLayout(doc) }
    assertThat(closed).isEqualTo(created)
  }

  @Test
  fun inspect_emptyTruncatedOrMalformedBytes_throwsIllegalArgument() {
    val player = RcliPlayer.standard()
    val validBytes = encodeGreetingDocument()
    val truncatedBytes = validBytes.copyOf(validBytes.size - 4)
    val negativeLengthStream = encodeDocument { wb ->
      writeV8Header(wb)
      wb.start(Operations.DATA_TEXT)
      wb.writeInt(50)
      wb.writeInt(-1)
    }
    val oomBomb = encodeDocument { wb ->
      writeV8Header(wb)
      wb.start(Operations.DATA_BITMAP_FONT)
      wb.writeInt(42)
      wb.writeInt(1)
      wb.writeInt(0x70000000)
    }
    val compressedOomBomb = encodeCompressedDocument(oomBomb)

    assertFailsWith<IllegalArgumentException> { player.inspect(byteArrayOf()) }
    assertFailsWith<IllegalArgumentException> { player.inspect(byteArrayOf(0xFF.toByte())) }
    assertFailsWith<IllegalArgumentException> { player.inspect(truncatedBytes) }
    assertFailsWith<IllegalArgumentException> { player.inspect(negativeLengthStream) }
    assertFailsWith<IllegalArgumentException> { player.inspect(oomBomb) }
    assertFailsWith<IllegalArgumentException> { player.inspect(compressedOomBomb) }
  }

  @Test
  fun inspect_documentWithBitmapData_doesNotInvokeCustomBitmapLoader() {
    var decodeCalls = 0
    val loader = BitmapLoader { _, _, _, _, _ ->
      decodeCalls++
      DecodedBitmap(width = 1, height = 1, argbPixels = intArrayOf(0xFF102030.toInt()))
    }
    val player = RcliPlayer.standard(bitmapLoader = loader)
    val bitmapBytes = encodeBitmapDocument()

    // Negative control: static inspection must never invoke the caller's BitmapLoader.
    val inspection = player.inspect(bitmapBytes)
    assertThat(inspection.compatibilityReport.diagnostics.map { it.opcode })
      .contains(Operations.DATA_BITMAP)
    assertThat(decodeCalls).isEqualTo(0)

    // Positive control: rendering a snapshot invokes the caller's BitmapLoader.
    player.renderSnapshot(bitmapBytes, TerminalMetrics(columns = 16, rows = 4))
    assertThat(decodeCalls).isEqualTo(1)
  }

  @Test
  fun renderSnapshot_themeVariablesAndClock_appliesOverridesAndSchedulesWakeDelay() {
    val clock = FakeTestClock(initialMillis = 5_000L)
    val player = RcliPlayer.standard(clock = clock)
    val metrics = TerminalMetrics(columns = 20, rows = 4)

    val overridden =
      player.renderSnapshot(
        bytes = encodeGreetingDocument(initialTitle = "Default", includeColorVar = true),
        metrics = metrics,
        theme = TerminalTheme.DARK,
        variables =
          mapOf("title" to "Overridden", "accent" to TerminalColor.Rgb(0xFFAA5500.toInt())),
      )
    assertThat(extractRowText(overridden.frame.grid, row = 0).trimEnd()).isEqualTo("Overridden")
    assertThat(overridden.frame.grid[0, 0].fg).isEqualTo(TerminalColor.Rgb(0xFFAA5500.toInt()))
    assertThat(overridden.needsRepaint).isFalse()
    assertThat(overridden.nextWakeDelayMs).isNull()

    val darkThemed =
      player.renderSnapshot(
        bytes = encodeThemedTextDocument(),
        metrics = metrics,
        theme = TerminalTheme.DARK,
      )
    assertThat(extractRowText(darkThemed.frame.grid, row = 0).trimEnd()).isEqualTo("DARK")
    assertThat(darkThemed.frame.grid[0, 0].fg).isEqualTo(TerminalColor.Rgb(DARK_THEME_ARGB))

    val wakeResult = player.renderSnapshot(encodeWakeInDocument(wakeSeconds = 0.25f), metrics)
    assertThat(wakeResult.needsRepaint).isTrue()
    assertThat(wakeResult.nextWakeDelayMs).isEqualTo(250L)

    val continuousResult = player.renderSnapshot(encodeContinuousAnimationDocument(), metrics)
    assertThat(continuousResult.needsRepaint).isTrue()
    assertThat(continuousResult.nextWakeDelayMs).isEqualTo(0L)

    // Negative controls: blank variable name or unsupported type throws IllegalArgumentException.
    assertFailsWith<IllegalArgumentException> {
      player.renderSnapshot(encodeGreetingDocument(), metrics, variables = mapOf("  " to "bad"))
    }
    assertFailsWith<IllegalArgumentException> {
      player.renderSnapshot(
        encodeGreetingDocument(),
        metrics,
        variables = mapOf("title" to Any()),
      )
    }
  }

  @Test
  fun renderToWire_positionedInlineAndFailingEmitter_emitsCorrectModeAndAlwaysClosesEmitter() {
    val createdEmitters = mutableListOf<RecordingFrameEmitter>()
    val player =
      RcliPlayer.custom(
        profile = StandardTerminalProfile(),
        emitterFactory =
          FrameEmitterFactory { viewport ->
            RecordingFrameEmitter(viewport).also { createdEmitters.add(it) }
          },
      )

    val inlineViewport =
      EmbeddedViewport.of(columns = 16, rows = 2, originCol = 3, inlineMode = true)
    val inlineWire = player.renderToWire(encodeGreetingDocument("Inline"), inlineViewport)
    assertThat(inlineWire).contains("Inline")
    assertThat(ABSOLUTE_CUP_REGEX.containsMatchIn(inlineWire)).isFalse()
    assertThat(createdEmitters.last().closeCount).isEqualTo(1)

    // Negative control: failing emitFull must still close the temporary AutoCloseable emitter,
    // preserving the primary emitFull exception with any close() failure attached as suppressed.
    val failingPlayer =
      RcliPlayer.custom(
        profile = StandardTerminalProfile(),
        emitterFactory =
          FrameEmitterFactory { viewport ->
            RecordingFrameEmitter(viewport).apply {
              failNextEmit = true
              failOnClose = true
              createdEmitters.add(this)
            }
          },
      )
    val absViewport = EmbeddedViewport.of(columns = 16, rows = 2, originCol = 2, originRow = 1)
    val failure =
      assertFailsWith<IllegalStateException> {
        failingPlayer.renderToWire(encodeGreetingDocument("Boom"), absViewport)
      }
    assertThat(failure.message).contains("emitFull")
    assertThat(failure.suppressed.map { it.message }).containsExactly("Simulated close failure")
    assertThat(createdEmitters.last().closeCount).isEqualTo(1)
  }
}
