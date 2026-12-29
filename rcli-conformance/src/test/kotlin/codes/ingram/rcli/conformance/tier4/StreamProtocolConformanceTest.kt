package codes.ingram.rcli.conformance.tier4

import codes.ingram.rcli.lib.EmbeddedViewport
import codes.ingram.rcli.lib.RcliPlayer
import codes.ingram.rcli.lib.StreamInboundMessage
import codes.ingram.rcli.lib.StreamOutboundMessage
import codes.ingram.rcli.lib.StreamProtocol
import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test

class StreamProtocolConformanceTest {
  private val decoder = Json {
    ignoreUnknownKeys = true
    classDiscriminator = "type"
  }

  @Test
  fun serve_fullNdjsonRoundTrip_emitsReadyReportFocusHostActionAndFrames() {
    val protocol =
      RcliPlayer.standard()
        .createStreamProtocol(initialViewport = EmbeddedViewport.of(columns = 20, rows = 8))
    val dynamicDocB64 =
      Base64.getEncoder().encodeToString(Tier4Fixtures.dynamicResizeAndThemeDocument("INITIAL"))
    val focusDocB64 = Base64.getEncoder().encodeToString(Tier4Fixtures.focusGridDocument())

    val outbound =
      runNdjsonSession(
        protocol,
        StreamInboundMessage.LoadDocument(dynamicDocB64),
        StreamInboundMessage.SetVariable(
          name = Tier4Fixtures.BANNER_VAR_NAME,
          stringValue = "UPDATED_BANNER",
        ),
        StreamInboundMessage.SetVariable(name = Tier4Fixtures.BANNER_VAR_NAME, clear = true),
        StreamInboundMessage.SetTheme("dark"),
        StreamInboundMessage.SetTheme("light"),
        StreamInboundMessage.Resize(columns = 28, rows = 10),
        StreamInboundMessage.LoadDocument(focusDocB64),
        StreamInboundMessage.KeyEvent(key = "tab"),
        StreamInboundMessage.KeyEvent(key = "enter"),
        StreamInboundMessage.MouseEvent(kind = "down", col = 14, row = 1),
        StreamInboundMessage.MouseEvent(kind = "up", col = 14, row = 1),
        StreamInboundMessage.MouseEvent(
          kind = "down",
          col = 0,
          row = 0,
          pixelX = 24f,
          pixelY = 48f,
        ),
        StreamInboundMessage.MouseEvent(
          kind = "up",
          col = 0,
          row = 0,
          pixelX = 24f,
          pixelY = 48f,
        ),
        StreamInboundMessage.Shutdown,
      )

    val ready = outbound.first() as StreamOutboundMessage.Ready
    assertThat(ready.profileId).isEqualTo("standard")
    assertThat(ready.columns).isEqualTo(20)
    assertThat(ready.rows).isEqualTo(8)

    val reports = outbound.filterIsInstance<StreamOutboundMessage.CompatibilityReport>()
    assertThat(reports).hasSize(2)
    assertThat(reports.all { it.unsupportedCount == 0 && it.supportedCount > 0 }).isTrue()

    val frames = outbound.filterIsInstance<StreamOutboundMessage.Frame>()
    assertThat(frames.any { it.wire.contains("UPDATED_BANNER") }).isTrue()
    assertThat(frames.count { it.wire.contains("INITIAL") }).isAtLeast(2)
    assertThat(frames.any { it.wire.contains("DARK_LABEL") }).isTrue()
    assertThat(frames.any { it.wire.contains("LIGHT_LABEL") }).isTrue()
    assertThat(frames.any { it.columns == 28 && it.rows == 10 }).isTrue()

    val focusEvents = outbound.filterIsInstance<StreamOutboundMessage.FocusChanged>()
    assertThat(focusEvents.map { it.focusedComponentId }).contains(Tier4Fixtures.FOCUS_TOP_LEFT_ID)

    val hostActions = outbound.filterIsInstance<StreamOutboundMessage.HostAction>()
    assertThat(hostActions.map { it.actionId })
      .containsExactly(
        Tier4Fixtures.ACTION_TOP_LEFT,
        Tier4Fixtures.ACTION_TOP_RIGHT,
        Tier4Fixtures.ACTION_BOTTOM_LEFT,
      )
      .inOrder()
    assertThat(outbound.filterIsInstance<StreamOutboundMessage.Error>()).isEmpty()
  }

  @Test
  fun serve_invalidMessagesAndOutOfBoundsMouse_emitsRecoverableErrorsWithoutMutatingSession() {
    val protocol =
      RcliPlayer.standard()
        .createStreamProtocol(initialViewport = EmbeddedViewport.of(columns = 20, rows = 8))
    val focusDocB64 = Base64.getEncoder().encodeToString(Tier4Fixtures.focusGridDocument())
    val inputLines =
      listOf(
        StreamProtocol.encodeInbound(StreamInboundMessage.LoadDocument(focusDocB64)),
        "{not-valid-json",
        StreamProtocol.encodeInbound(StreamInboundMessage.SetTheme("sepia")),
        StreamProtocol.encodeInbound(
          StreamInboundMessage.MouseEvent(kind = "down", col = 50, row = 50),
        ),
        StreamProtocol.encodeInbound(
          StreamInboundMessage.MouseEvent(kind = "up", col = 50, row = 50),
        ),
        StreamProtocol.encodeInbound(StreamInboundMessage.Shutdown),
        // Trailing command after shutdown must never be processed.
        StreamProtocol.encodeInbound(StreamInboundMessage.KeyEvent(key = "tab")),
      )

    val output = ByteArrayOutputStream()
    protocol.serve(
      ByteArrayInputStream(inputLines.joinToString("\n", postfix = "\n").toByteArray()),
      output,
    )
    val outbound = decodeOutbound(output)

    val errors = outbound.filterIsInstance<StreamOutboundMessage.Error>()
    assertThat(errors.map { it.code }).containsExactly("invalid_json", "invalid_theme").inOrder()
    assertThat(outbound.filterIsInstance<StreamOutboundMessage.HostAction>()).isEmpty()
    assertThat(outbound.filterIsInstance<StreamOutboundMessage.FocusChanged>()).isEmpty()
  }

  private fun runNdjsonSession(
    protocol: StreamProtocol,
    vararg messages: StreamInboundMessage,
  ): List<StreamOutboundMessage> {
    val payload =
      messages.joinToString("\n", postfix = "\n") { StreamProtocol.encodeInbound(it) }.toByteArray()
    val output = ByteArrayOutputStream()
    protocol.serve(ByteArrayInputStream(payload), output)
    return decodeOutbound(output)
  }

  private fun decodeOutbound(output: ByteArrayOutputStream): List<StreamOutboundMessage> =
    output
      .toString(Charsets.UTF_8)
      .lineSequence()
      .filter { it.isNotBlank() }
      .map { decoder.decodeFromString(StreamOutboundMessage.serializer(), it) }
      .toList()
}
