package codes.ingram.rcli.lib

import androidx.compose.remote.core.RcProfiles
import androidx.compose.remote.core.RemoteClock
import androidx.compose.remote.core.focus.FocusManager
import androidx.compose.remote.core.operations.layout.ClickModifierOperation
import androidx.compose.remote.core.operations.layout.ContainerEnd
import androidx.compose.remote.core.operations.layout.LayoutComponentContent
import androidx.compose.remote.core.operations.layout.PropertyBundleLookupOperation
import androidx.compose.remote.core.operations.layout.PropertyBundleModifierOperation
import androidx.compose.remote.core.operations.layout.PropertyKeys
import androidx.compose.remote.core.operations.layout.RootLayoutComponent
import androidx.compose.remote.core.operations.layout.managers.BoxLayout
import androidx.compose.remote.core.operations.layout.managers.ColumnLayout
import androidx.compose.remote.core.operations.layout.modifiers.HeightModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.HostActionOperation
import androidx.compose.remote.core.operations.layout.modifiers.WidthModifierOperation
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalMetrics
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.io.SequenceInputStream
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.Collections
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions

class StreamProtocolTest {
  @Test
  fun serve_emptyInput_emitsReadyAndExitsCleanly() {
    val protocol =
      RcliPlayer.standard()
        .createStreamProtocol(initialViewport = EmbeddedViewport.of(columns = 40, rows = 12))
    val messages = runSession(protocol, ByteArray(0))

    assertEquals(1, messages.size)
    val ready = assertIs<StreamOutboundMessage.Ready>(messages.single())
    assertEquals("standard", ready.profileId)
    assertEquals(40, ready.columns)
    assertEquals(12, ready.rows)
    assertEquals("truecolor", ready.capabilities.ansiLevel)
    assertFalse(ready.capabilities.inlineGraphics)
  }

  @Test
  fun serve_loadDocumentBase64_emitsCompatibilityReportAndFrame() {
    val protocol =
      RcliPlayer.standard()
        .createStreamProtocol(initialViewport = EmbeddedViewport.of(columns = 24, rows = 6))
    val docBytes = encodeGreetingDocument(initialTitle = "StreamHello")
    val input =
      ndjsonBytes(
        StreamProtocol.encodeInbound(
          StreamInboundMessage.LoadDocument(Base64.getEncoder().encodeToString(docBytes)),
        ),
        StreamProtocol.encodeInbound(StreamInboundMessage.Shutdown),
      )

    val messages = runSession(protocol, input)
    assertEquals(3, messages.size)
    assertIs<StreamOutboundMessage.Ready>(messages[0])
    val report = assertIs<StreamOutboundMessage.CompatibilityReport>(messages[1])
    assertEquals("standard", report.profileId)
    assertTrue(report.supportedCount > 0)
    assertEquals(0, report.unsupportedCount)
    val frame = assertIs<StreamOutboundMessage.Frame>(messages[2])
    assertEquals(24, frame.columns)
    assertEquals(6, frame.rows)
    assertTrue(frame.wire.contains("StreamHello"))
  }

  @Test
  fun serve_loadDocumentBinaryFrame_emitsReportFrameAndSupportsSubsequentNdjson() {
    val protocol =
      RcliPlayer.standard()
        .createStreamProtocol(initialViewport = EmbeddedViewport.of(columns = 24, rows = 6))
    val docBytes = encodeGreetingDocument(initialTitle = "BinaryTitle")
    val input =
      ByteArrayOutputStream()
        .apply {
          write(binaryFrame(docBytes))
          write(
            ndjsonBytes(
              StreamProtocol.encodeInbound(
                StreamInboundMessage.SetVariable(name = "title", stringValue = "FreshBanner"),
              ),
              StreamProtocol.encodeInbound(StreamInboundMessage.Shutdown),
            ),
          )
        }
        .toByteArray()

    val messages = runSession(protocol, input)
    assertEquals(4, messages.size)
    assertIs<StreamOutboundMessage.Ready>(messages[0])
    assertIs<StreamOutboundMessage.CompatibilityReport>(messages[1])
    val firstFrame = assertIs<StreamOutboundMessage.Frame>(messages[2])
    assertTrue(firstFrame.wire.contains("BinaryTitle"))
    val secondFrame = assertIs<StreamOutboundMessage.Frame>(messages[3])
    assertTrue(secondFrame.wire.contains("FreshBanner"))
  }

  @Test
  fun serve_invalidDocumentBytes_emitsNonFatalErrorAndPreservesSession() {
    val protocol =
      RcliPlayer.standard()
        .createStreamProtocol(initialViewport = EmbeddedViewport.of(columns = 24, rows = 6))
    val validDoc = encodeGreetingDocument(initialTitle = "StableDoc")
    val input =
      ByteArrayOutputStream()
        .apply {
          write(binaryFrame(validDoc))
          write(ndjsonBytes(StreamProtocol.encodeInbound(StreamInboundMessage.LoadDocument("!!!"))))
          write(binaryFrame(byteArrayOf(0x01, 0x02, 0x03)))
          write(binaryFrame(ByteArray(0)))
          write(
            ndjsonBytes(
              StreamProtocol.encodeInbound(
                StreamInboundMessage.SetVariable(name = "title", stringValue = "XYZ123456"),
              ),
              StreamProtocol.encodeInbound(StreamInboundMessage.Shutdown),
            ),
          )
        }
        .toByteArray()

    val messages = runSession(protocol, input)
    val errors = messages.filterIsInstance<StreamOutboundMessage.Error>()
    assertEquals(3, errors.size)
    assertTrue(errors.all { it.code == "invalid_document" })
    val lastFrame = assertIs<StreamOutboundMessage.Frame>(messages.last())
    assertTrue(lastFrame.wire.contains("XYZ123456"))
  }

  @Test
  fun serve_negativeBinaryFrameLength_emitsFatalErrorAndTerminatesSession() {
    val protocol = RcliPlayer.standard().createStreamProtocol()
    val validDoc = encodeGreetingDocument(initialTitle = "ShouldNotLoad")
    val input =
      ByteArrayOutputStream()
        .apply {
          write(StreamProtocol.BINARY_FRAME_MAGIC.toInt())
          write(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(-1).array())
          write(
            ndjsonBytes(
              StreamProtocol.encodeInbound(
                StreamInboundMessage.LoadDocument(Base64.getEncoder().encodeToString(validDoc)),
              ),
            ),
          )
        }
        .toByteArray()

    val messages = runSession(protocol, input)
    assertEquals(2, messages.size)
    assertIs<StreamOutboundMessage.Ready>(messages[0])
    val error = assertIs<StreamOutboundMessage.Error>(messages[1])
    assertEquals("invalid_binary_frame", error.code)
  }

  @Test
  fun serve_oversizedBinaryFrame_emitsFatalErrorAndTerminatesSession() {
    val protocol = RcliPlayer.standard().createStreamProtocol(maxFrameBytes = 64)
    val input =
      ByteArrayOutputStream()
        .apply {
          write(StreamProtocol.BINARY_FRAME_MAGIC.toInt())
          write(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(128).array())
          write(ByteArray(128))
          write(ndjsonBytes(StreamProtocol.encodeInbound(StreamInboundMessage.Shutdown)))
        }
        .toByteArray()

    val messages = runSession(protocol, input)
    assertEquals(2, messages.size)
    assertIs<StreamOutboundMessage.Ready>(messages[0])
    val error = assertIs<StreamOutboundMessage.Error>(messages[1])
    assertEquals("frame_too_large", error.code)
  }

  @Test
  fun serve_oversizedJsonLine_emitsFatalErrorAndTerminatesSession() {
    val protocol = RcliPlayer.standard().createStreamProtocol(maxFrameBytes = 32)
    val longLine = """{"type":"set_theme","theme":"${"x".repeat(64)}"}"""
    val input =
      ndjsonBytes(longLine, StreamProtocol.encodeInbound(StreamInboundMessage.SetTheme("dark")))

    val messages = runSession(protocol, input)
    assertEquals(2, messages.size)
    assertIs<StreamOutboundMessage.Ready>(messages[0])
    val error = assertIs<StreamOutboundMessage.Error>(messages[1])
    assertEquals("frame_too_large", error.code)
  }

  @Test
  fun serve_truncatedBinaryFrame_emitsFatalErrorAndTerminatesSession() {
    val protocol = RcliPlayer.standard().createStreamProtocol()
    val input =
      ByteArrayOutputStream()
        .apply {
          write(StreamProtocol.BINARY_FRAME_MAGIC.toInt())
          write(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(20).array())
          write(byteArrayOf(1, 2, 3, 4, 5))
        }
        .toByteArray()

    val messages = runSession(protocol, input)
    assertEquals(2, messages.size)
    assertIs<StreamOutboundMessage.Ready>(messages[0])
    val error = assertIs<StreamOutboundMessage.Error>(messages[1])
    assertEquals("invalid_binary_frame", error.code)
  }

  @Test
  fun serve_resizePartialAndInline_preservesOmittedOriginInlineAndCellMetrics() {
    val absoluteViewport =
      EmbeddedViewport(
        metrics =
          TerminalMetrics(
            columns = 20,
            rows = 8,
            cellPixelWidth = 10f,
            cellPixelHeight = 20f,
            density = 2f,
          ),
        originCol = 4,
        originRow = 2,
        inlineMode = false,
      )
    val protocol = RcliPlayer.standard().createStreamProtocol(initialViewport = absoluteViewport)
    val input =
      ByteArrayOutputStream()
        .apply {
          write(binaryFrame(encodeInteractiveActionsDocument()))
          write(
            ndjsonBytes(
              StreamProtocol.encodeInbound(StreamInboundMessage.Resize(columns = 30, rows = 10)),
              // Host pixel (45, 45) with originCol=4, originRow=2, cell=10x20 => local (5, 5),
              // inside box 10 [0, 64) x [0, 32).
              StreamProtocol.encodeInbound(
                StreamInboundMessage.MouseEvent(
                  kind = "down",
                  col = 4,
                  row = 2,
                  pixelX = 45f,
                  pixelY = 45f,
                ),
              ),
              StreamProtocol.encodeInbound(
                StreamInboundMessage.MouseEvent(
                  kind = "up",
                  col = 4,
                  row = 2,
                  pixelX = 45f,
                  pixelY = 45f,
                ),
              ),
              StreamProtocol.encodeInbound(StreamInboundMessage.Shutdown),
            ),
          )
        }
        .toByteArray()

    val messages = runSession(protocol, input)
    val frames = messages.filterIsInstance<StreamOutboundMessage.Frame>()
    val resizedFrame = frames[1]
    assertEquals(30, resizedFrame.columns)
    assertEquals(10, resizedFrame.rows)
    // 1-based ANSI CUP at originRow=2, originCol=4 => row 3, col 5.
    assertTrue(resizedFrame.wire.contains("\u001b[3;5H"))
    val actions = messages.filterIsInstance<StreamOutboundMessage.HostAction>()
    assertTrue(actions.any { it.actionId == 101 })

    // Inline mode preservation negative control: no absolute CUP emitted after partial resize.
    val inlineProtocol =
      RcliPlayer.standard()
        .createStreamProtocol(
          initialViewport = EmbeddedViewport.of(columns = 20, rows = 4, inlineMode = true),
        )
    val inlineInput =
      ByteArrayOutputStream()
        .apply {
          write(binaryFrame(encodeGreetingDocument(initialTitle = "Inline")))
          write(
            ndjsonBytes(
              StreamProtocol.encodeInbound(StreamInboundMessage.Resize(columns = 28, rows = 5)),
              StreamProtocol.encodeInbound(StreamInboundMessage.Shutdown),
            ),
          )
        }
        .toByteArray()
    val inlineFrames =
      runSession(inlineProtocol, inlineInput).filterIsInstance<StreamOutboundMessage.Frame>()
    assertEquals(2, inlineFrames.size)
    assertEquals(28, inlineFrames[1].columns)
    assertEquals(5, inlineFrames[1].rows)
    assertFalse(ABSOLUTE_CUP_REGEX.containsMatchIn(inlineFrames[1].wire))
  }

  @Test
  fun serve_resizeOutOfBoundsOrOom_emitsNonFatalInvalidResizeWithoutPoisoning() {
    val protocol =
      RcliPlayer.standard()
        .createStreamProtocol(initialViewport = EmbeddedViewport.of(columns = 20, rows = 6))
    val input =
      ByteArrayOutputStream()
        .apply {
          write(binaryFrame(encodeGreetingDocument(initialTitle = "BeforeResize")))
          write(
            ndjsonBytes(
              """{"type":"resize","columns":100000,"rows":100000}""",
              StreamProtocol.encodeInbound(StreamInboundMessage.Resize(columns = 0, rows = 6)),
              StreamProtocol.encodeInbound(
                StreamInboundMessage.Resize(
                  columns = 20,
                  rows = 6,
                  originRow = 2,
                  inlineMode = true,
                ),
              ),
              StreamProtocol.encodeInbound(
                StreamInboundMessage.SetVariable(name = "title", stringValue = "IntactView"),
              ),
              StreamProtocol.encodeInbound(StreamInboundMessage.Shutdown),
            ),
          )
        }
        .toByteArray()

    val messages = runSession(protocol, input)
    val errors = messages.filterIsInstance<StreamOutboundMessage.Error>()
    assertEquals(3, errors.size)
    assertTrue(errors.all { it.code == "invalid_resize" })
    val lastFrame = assertIs<StreamOutboundMessage.Frame>(messages.last())
    assertEquals(20, lastFrame.columns)
    assertEquals(6, lastFrame.rows)
    assertTrue(lastFrame.wire.contains("IntactView"))
  }

  @Test
  fun serve_requestFrameAfterClockAdvances_emitsOnlyWhatMoved() {
    val clock = FakeTestClock(initialMillis = 1_000L)
    val protocol =
      RcliPlayer.standard(clock = clock)
        .createStreamProtocol(initialViewport = EmbeddedViewport.of(columns = 20, rows = 3))
    val requestFrame = StreamProtocol.encodeInbound(StreamInboundMessage.RequestFrame)
    val advanceClock =
      object : InputStream() {
        override fun read(): Int = (-1).also { clock.advanceBy(3_000L) }
      }
    val input =
      SequenceInputStream(
        Collections.enumeration(
          listOf(
            ByteArrayInputStream(binaryFrame(encodeSecondsDocument())),
            ByteArrayInputStream(ndjsonBytes(requestFrame)),
            advanceClock,
            ByteArrayInputStream(ndjsonBytes(requestFrame)),
          ),
        ),
      )

    val frames = runSession(protocol, input).filterIsInstance<StreamOutboundMessage.Frame>()

    assertEquals(3, frames.size)
    assertTrue(frames.all { it.needsRepaint && it.nextWakeDelayMs != null })
    assertEquals("1", visibleText(frames[0].wire))
    assertEquals("", frames[1].wire)
    assertEquals("4", visibleText(frames[2].wire))
  }

  @Test
  fun serve_requestFrameWithoutDocument_emitsNonFatalError() {
    val protocol = RcliPlayer.standard().createStreamProtocol()
    val input =
      ByteArrayOutputStream()
        .apply {
          write(ndjsonBytes(StreamProtocol.encodeInbound(StreamInboundMessage.RequestFrame)))
          write(binaryFrame(encodeGreetingDocument(initialTitle = "StillServed")))
        }
        .toByteArray()

    val messages = runSession(protocol, input)

    val error = assertIs<StreamOutboundMessage.Error>(messages[1])
    assertEquals("invalid_request_frame", error.code)
    val frame = assertIs<StreamOutboundMessage.Frame>(messages.last())
    assertTrue(frame.wire.contains("StillServed"))
  }

  @Test
  fun constructor_outOfBoundsViewportOrNonPositiveMaxFrameBytes_throwsIllegalArgument() {
    val player = RcliPlayer.standard()
    assertFailsWith<IllegalArgumentException> { StreamProtocol(player, maxFrameBytes = 0) }
    assertFailsWith<IllegalArgumentException> { StreamProtocol(player, maxFrameBytes = -10) }
    assertFailsWith<IllegalArgumentException> {
      StreamProtocol(
        player,
        initialViewport =
          EmbeddedViewport.of(columns = StreamProtocol.MAX_VIEWPORT_COLS + 1, rows = 1),
      )
    }
    assertFailsWith<IllegalArgumentException> {
      StreamProtocol(player, initialViewport = EmbeddedViewport.of(columns = 1000, rows = 1000))
    }
  }
}

class StreamProtocolInteractionTest {
  @Test
  fun serve_keyEventTabShiftTabEnterAndEscape_tracksFocusAndEmitsHostActions() {
    val protocol =
      RcliPlayer.standard()
        .createStreamProtocol(initialViewport = EmbeddedViewport.of(columns = 24, rows = 8))
    val input =
      ByteArrayOutputStream()
        .apply {
          write(binaryFrame(encodeInteractiveActionsDocument()))
          write(
            ndjsonBytes(
              StreamProtocol.encodeInbound(StreamInboundMessage.KeyEvent(key = "tab")),
              StreamProtocol.encodeInbound(StreamInboundMessage.KeyEvent(key = "tab")),
              StreamProtocol.encodeInbound(
                StreamInboundMessage.KeyEvent(key = "tab", modifiers = listOf("shift")),
              ),
              StreamProtocol.encodeInbound(StreamInboundMessage.KeyEvent(key = "enter")),
              StreamProtocol.encodeInbound(StreamInboundMessage.KeyEvent(key = "escape")),
              StreamProtocol.encodeInbound(StreamInboundMessage.Shutdown),
            ),
          )
        }
        .toByteArray()

    val messages = runSession(protocol, input)
    val focusEvents =
      messages.filterIsInstance<StreamOutboundMessage.FocusChanged>().map { it.focusedComponentId }
    assertEquals(listOf(10, 20, 10, null), focusEvents)

    val hostActions = messages.filterIsInstance<StreamOutboundMessage.HostAction>()
    assertTrue(hostActions.any { it.actionId == 101 && it.metadata.isNullOrEmpty() })
    assertTrue(hostActions.any { it.actionId == 102 && it.metadata == "metaPayload" })
    assertTrue(
      hostActions.any {
        it.name == "submitAction" && it.value == "77" && it.valueType == "int"
      },
    )
  }

  @Test
  fun serve_propertyBundleLookupFocus_tracksGainSwitchLossAndSurvivesFailedLoad() {
    val protocol =
      RcliPlayer.standard()
        .createStreamProtocol(initialViewport = EmbeddedViewport.of(columns = 24, rows = 8))
    val input =
      ByteArrayOutputStream()
        .apply {
          write(binaryFrame(encodePropertyBundleLookupFocusDocument()))
          write(
            ndjsonBytes(
              StreamProtocol.encodeInbound(StreamInboundMessage.KeyEvent(key = "tab")),
            ),
          )
          // Failed load while component 10 is focused must clear candidateContext without
          // corrupting activeContext or losing focus tracking.
          write(binaryFrame(byteArrayOf(0x01, 0x02, 0x03)))
          write(
            ndjsonBytes(
              StreamProtocol.encodeInbound(StreamInboundMessage.KeyEvent(key = "tab")),
              StreamProtocol.encodeInbound(
                StreamInboundMessage.KeyEvent(key = "tab", modifiers = listOf("shift")),
              ),
              StreamProtocol.encodeInbound(StreamInboundMessage.KeyEvent(key = "escape")),
              StreamProtocol.encodeInbound(StreamInboundMessage.Shutdown),
            ),
          )
        }
        .toByteArray()

    val messages = runSession(protocol, input)
    assertEquals(1, messages.filterIsInstance<StreamOutboundMessage.Error>().size)
    val focusEvents =
      messages.filterIsInstance<StreamOutboundMessage.FocusChanged>().map { it.focusedComponentId }
    assertEquals(listOf(10, 20, 10, null), focusEvents)
  }

  @Test
  fun serve_mouseEventWithPixelsAndModifiers_triggersInBoundsActionAndRejectsOutOfBounds() {
    val viewport = EmbeddedViewport.of(columns = 20, rows = 8, originCol = 3, originRow = 2)
    val protocol = RcliPlayer.standard().createStreamProtocol(initialViewport = viewport)
    // Default cell metrics are 8x16 => origin pixel is (24, 32).
    // Box 10 occupies local [0, 64) x [0, 32) => host pixels [24, 88) x [32, 64).
    val input =
      ByteArrayOutputStream()
        .apply {
          write(binaryFrame(encodeInteractiveActionsDocument()))
          write(
            ndjsonBytes(
              // Out-of-bounds negative control (host col 0, row 0 is before origin (3, 2)).
              StreamProtocol.encodeInbound(
                StreamInboundMessage.MouseEvent(
                  kind = "down",
                  col = 0,
                  row = 0,
                  pixelX = 4f,
                  pixelY = 4f,
                  modifiers = listOf("ctrl"),
                ),
              ),
              StreamProtocol.encodeInbound(
                StreamInboundMessage.MouseEvent(
                  kind = "up",
                  col = 0,
                  row = 0,
                  pixelX = 4f,
                  pixelY = 4f,
                  modifiers = listOf("ctrl"),
                ),
              ),
              // In-bounds click on Box 10.
              StreamProtocol.encodeInbound(
                StreamInboundMessage.MouseEvent(
                  kind = "down",
                  col = 4,
                  row = 2,
                  pixelX = 36f,
                  pixelY = 40f,
                  modifiers = listOf("shift", "ctrl"),
                ),
              ),
              StreamProtocol.encodeInbound(
                StreamInboundMessage.MouseEvent(
                  kind = "up",
                  col = 4,
                  row = 2,
                  pixelX = 36f,
                  pixelY = 40f,
                  modifiers = listOf("shift", "ctrl"),
                ),
              ),
              StreamProtocol.encodeInbound(StreamInboundMessage.Shutdown),
            ),
          )
        }
        .toByteArray()

    val messages = runSession(protocol, input)
    val actionIds =
      messages.filterIsInstance<StreamOutboundMessage.HostAction>().mapNotNull { it.actionId }
    assertEquals(listOf(101, 102), actionIds)
    assertTrue(messages.filterIsInstance<StreamOutboundMessage.Error>().isEmpty())
  }

  @Test
  fun serve_malformedNdjsonAndNonPrimitiveType_emitsNonFatalJsonErrorAndContinues() {
    val protocol =
      RcliPlayer.standard()
        .createStreamProtocol(initialViewport = EmbeddedViewport.of(columns = 20, rows = 6))
    val docBase64 = Base64.getEncoder().encodeToString(encodeGreetingDocument(initialTitle = "OK"))
    val input =
      ndjsonBytes(
        "{not valid json",
        """{"type":"unknown_command"}""",
        """{"type":[]}""",
        """{"type":{}}""",
        StreamProtocol.encodeInbound(StreamInboundMessage.LoadDocument(docBase64)),
        StreamProtocol.encodeInbound(StreamInboundMessage.Shutdown),
      )

    val messages = runSession(protocol, input)
    val errors = messages.filterIsInstance<StreamOutboundMessage.Error>()
    assertEquals(4, errors.size)
    assertTrue(errors.all { it.code == "invalid_json" })
    val frame = assertIs<StreamOutboundMessage.Frame>(messages.last())
    assertTrue(frame.wire.contains("OK"))
  }

  @Test
  fun serve_setThemeAndVariable_updatesRenderedWireFrame() {
    val protocol =
      RcliPlayer.standard()
        .createStreamProtocol(
          initialViewport = EmbeddedViewport.of(columns = 20, rows = 4),
          initialTheme = TerminalTheme.LIGHT,
        )
    val input =
      ByteArrayOutputStream()
        .apply {
          write(binaryFrame(encodeThemedTextDocument()))
          write(
            ndjsonBytes(
              StreamProtocol.encodeInbound(StreamInboundMessage.SetTheme("dark")),
              StreamProtocol.encodeInbound(StreamInboundMessage.SetTheme("invalid_theme")),
              StreamProtocol.encodeInbound(StreamInboundMessage.Shutdown),
            ),
          )
        }
        .toByteArray()

    val messages = runSession(protocol, input)
    val frames = messages.filterIsInstance<StreamOutboundMessage.Frame>()
    assertEquals(2, frames.size)
    assertTrue(frames[0].wire.contains("LIGHT"))
    assertTrue(frames[1].wire.contains("DARK"))
    assertNotEquals(frames[0].wire, frames[1].wire)
    val error = assertIs<StreamOutboundMessage.Error>(messages.last())
    assertEquals("invalid_theme", error.code)
  }

  @Test
  fun serve_concurrentSessionsWithDefaultAndSystemClock_completeWithoutErrors() {
    val defaultProtocol =
      RcliPlayer.standard()
        .createStreamProtocol(initialViewport = EmbeddedViewport.of(columns = 20, rows = 4))
    val systemClockProtocol =
      RcliPlayer.standard(clock = RemoteClock.SYSTEM)
        .createStreamProtocol(initialViewport = EmbeddedViewport.of(columns = 20, rows = 4))
    val docBytes = encodeGreetingDocument(initialTitle = "Concurrent")
    val pool = Executors.newFixedThreadPool(8)
    try {
      val tasks =
        (0 until 16).map { index ->
          val protocol = if (index % 2 == 0) defaultProtocol else systemClockProtocol
          Callable {
            val input =
              ByteArrayOutputStream()
                .apply {
                  write(binaryFrame(docBytes))
                  write(
                    ndjsonBytes(
                      StreamProtocol.encodeInbound(
                        StreamInboundMessage.SetVariable(name = "title", stringValue = "T$index"),
                      ),
                      StreamProtocol.encodeInbound(StreamInboundMessage.Shutdown),
                    ),
                  )
                }
                .toByteArray()
            val messages = runSession(protocol, input)
            assertTrue(messages.filterIsInstance<StreamOutboundMessage.Error>().isEmpty())
            assertTrue(
              messages
                .filterIsInstance<StreamOutboundMessage.Frame>()
                .last()
                .wire
                .contains("T$index"),
            )
          }
        }
      val futures = pool.invokeAll(tasks)
      for (future in futures) {
        future.get(15, TimeUnit.SECONDS)
      }
    } finally {
      pool.shutdownNow()
    }
  }

  @Test
  fun serveUnixSocket_acceptSingleConnection_servesClientAndUnlinksSocket() {
    Assumptions.assumeTrue(
      UnixDomainSocketSupport.isSupported(),
      "Unix domain sockets require JDK 16+",
    )
    val tempDir: Path = Files.createTempDirectory("rcli-sp")
    val socketPath = tempDir.resolve("s.sock")
    val protocol =
      RcliPlayer.standard()
        .createStreamProtocol(initialViewport = EmbeddedViewport.of(columns = 20, rows = 4))
    val executor = Executors.newSingleThreadExecutor()
    try {
      val serverFuture = executor.submit {
        protocol.serveUnixSocket(socketPath, acceptSingleConnection = true)
      }
      waitForSocketFile(socketPath)

      UnixDomainSocketSupport.connect(socketPath).use { client ->
        val reader =
          BufferedReader(InputStreamReader(Channels.newInputStream(client), Charsets.UTF_8))
        val writer = OutputStreamWriter(Channels.newOutputStream(client), Charsets.UTF_8)

        val ready = decodeOutbound(reader.readLine())
        assertIs<StreamOutboundMessage.Ready>(ready)

        val docBase64 =
          Base64.getEncoder().encodeToString(encodeGreetingDocument(initialTitle = "UdsHello"))
        writer.write(
          StreamProtocol.encodeInbound(StreamInboundMessage.LoadDocument(docBase64)) + "\n",
        )
        writer.flush()

        assertIs<StreamOutboundMessage.CompatibilityReport>(decodeOutbound(reader.readLine()))
        val frame = assertIs<StreamOutboundMessage.Frame>(decodeOutbound(reader.readLine()))
        assertTrue(frame.wire.contains("UdsHello"))

        writer.write(StreamProtocol.encodeInbound(StreamInboundMessage.Shutdown) + "\n")
        writer.flush()
        assertNull(reader.readLine())
      }

      serverFuture.get(10, TimeUnit.SECONDS)
      assertFalse(Files.exists(socketPath))
    } finally {
      executor.shutdownNow()
      Files.deleteIfExists(socketPath)
      Files.deleteIfExists(tempDir)
    }
  }

  @Test
  fun encodeInbound_allVariants_roundTripsWithDecodeInbound() {
    val samples =
      listOf(
        StreamInboundMessage.LoadDocument("AAAA"),
        StreamInboundMessage.SetVariable(name = "title", stringValue = "Hi"),
        StreamInboundMessage.SetTheme("dark"),
        StreamInboundMessage.Resize(columns = 80, rows = 24, originCol = 2, originRow = 1),
        StreamInboundMessage.KeyEvent(key = "tab", modifiers = listOf("shift"), repeat = true),
        StreamInboundMessage.MouseEvent(
          kind = "down",
          col = 3,
          row = 4,
          pixelX = 25f,
          pixelY = 65f,
          modifiers = listOf("ctrl"),
        ),
        StreamInboundMessage.Shutdown,
      )
    for (sample in samples) {
      val encoded = StreamProtocol.encodeInbound(sample)
      assertEquals(sample, StreamProtocol.decodeInbound(encoded))
    }
  }
}

private fun runSession(protocol: StreamProtocol, input: ByteArray): List<StreamOutboundMessage> =
  runSession(protocol, ByteArrayInputStream(input))

private fun runSession(
  protocol: StreamProtocol,
  input: InputStream,
): List<StreamOutboundMessage> {
  val output = ByteArrayOutputStream()
  protocol.serve(input, output)
  val lines = output.toString(Charsets.UTF_8).lineSequence().filter { it.isNotBlank() }.toList()
  return lines.map(::decodeOutbound)
}

private fun visibleText(wire: String): String =
  wire.replace(Regex("\u001b\\[[0-9;]*[A-Za-z]"), "").trim()

private fun decodeOutbound(line: String): StreamOutboundMessage =
  STREAM_PROTOCOL_JSON.decodeFromString(StreamOutboundMessage.serializer(), line)

private fun ndjsonBytes(vararg lines: String): ByteArray =
  (lines.joinToString("\n") + "\n").toByteArray(Charsets.UTF_8)

private fun binaryFrame(payload: ByteArray): ByteArray =
  ByteArrayOutputStream()
    .apply {
      write(StreamProtocol.BINARY_FRAME_MAGIC.toInt())
      write(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(payload.size).array())
      write(payload)
    }
    .toByteArray()

private fun waitForSocketFile(socketPath: Path) {
  val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
  while (!Files.exists(socketPath) && System.nanoTime() < deadline) {
    Thread.sleep(10)
  }
  assertTrue(Files.exists(socketPath), "Socket file was not created at $socketPath")
}

private fun encodePropertyBundleLookupFocusDocument(): ByteArray = encodeDocument { wb ->
  writeV8Header(
    wb,
    width = 160,
    height = 128,
    profiles = RcProfiles.PROFILE_ANDROIDX or RcProfiles.PROFILE_EXPERIMENTAL,
  )
  RootLayoutComponent.apply(wb, 1)
  ColumnLayout.apply(wb, 2, -1, 0, 0, 0f)
  LayoutComponentContent.apply(wb, 3)

  // Box 10 with two PropertyBundleLookupOperations for PropertyKeys.FOCUSED.
  BoxLayout.apply(wb, 10, -1, 0, 0)
  WidthModifierOperation.apply(wb, 0, 64f)
  HeightModifierOperation.apply(wb, 0, 32f)
  PropertyBundleModifierOperation.apply(
    wb,
    100,
    -1,
    intArrayOf(PropertyKeys.FOCUSED, PropertyKeys.CAN_FOCUS),
    intArrayOf(FocusManager.FOCUSED_FALSE, FocusManager.CAN_FOCUS_TRUE),
  )
  ClickModifierOperation.apply(wb)
  HostActionOperation.apply(wb, 101)
  ContainerEnd.apply(wb)
  PropertyBundleLookupOperation.apply(wb, 501, 10, PropertyKeys.FOCUSED, FocusManager.FOCUSED_FALSE)
  PropertyBundleLookupOperation.apply(wb, 502, 10, PropertyKeys.FOCUSED, FocusManager.FOCUSED_FALSE)
  ContainerEnd.apply(wb)

  // Box 20 with one PropertyBundleLookupOperation for PropertyKeys.FOCUSED.
  BoxLayout.apply(wb, 20, -1, 0, 0)
  WidthModifierOperation.apply(wb, 0, 64f)
  HeightModifierOperation.apply(wb, 0, 32f)
  PropertyBundleModifierOperation.apply(
    wb,
    200,
    -1,
    intArrayOf(PropertyKeys.FOCUSED, PropertyKeys.CAN_FOCUS),
    intArrayOf(FocusManager.FOCUSED_FALSE, FocusManager.CAN_FOCUS_TRUE),
  )
  PropertyBundleLookupOperation.apply(wb, 601, 20, PropertyKeys.FOCUSED, FocusManager.FOCUSED_FALSE)
  ContainerEnd.apply(wb)

  ContainerEnd.apply(wb)
  ContainerEnd.apply(wb)
  ContainerEnd.apply(wb)
}
