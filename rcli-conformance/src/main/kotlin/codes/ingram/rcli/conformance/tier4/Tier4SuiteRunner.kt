package codes.ingram.rcli.conformance.tier4

import androidx.compose.remote.core.operations.layout.managers.ColumnLayout
import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.lib.EmbeddedViewport
import codes.ingram.rcli.lib.RcliPlayer
import codes.ingram.rcli.lib.StreamInboundMessage
import codes.ingram.rcli.lib.StreamOutboundMessage
import codes.ingram.rcli.lib.StreamProtocol
import codes.ingram.rcli.tty.TerminalSize
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.Collections
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json

/** Result of a single Tier 4 interactive conformance verification scenario. */
data class Tier4CheckResult(val id: String, val passed: Boolean, val detail: String = "")

/** Aggregated Tier 4 interactive conformance results across all interactive checks. */
data class Tier4SuiteResult(val results: List<Tier4CheckResult>) {
  val totalCount: Int = results.size
  val passedCount: Int = results.count { it.passed }
  val failedCount: Int = results.count { !it.passed }
  val passed: Boolean = totalCount > 0 && failedCount == 0
  val failures: List<Tier4CheckResult> = Collections.unmodifiableList(results.filter { !it.passed })
}

/**
 * Executes the live Tier 4 interactive conformance suite (1D/2D focus & Kitty CSI-u, SGR 1006
 * pointer & scroll, Mode 2048/SIGWINCH resize & Mode 2031 theme, clean teardown, and
 * `StreamProtocol` NDJSON round-trip) for conformance reporting.
 */
object Tier4SuiteRunner {
  private val streamDecoder: Json = Json {
    ignoreUnknownKeys = true
    classDiscriminator = "type"
  }

  /** Runs all 5 Tier 4 interactive conformance scenarios deterministically headlessly. */
  fun runSuite(): Tier4SuiteResult {
    val checks =
      listOf(
        runCheck("focus_navigation", ::verifyFocusNavigation),
        runCheck("sgr_pointer_and_scroll", ::verifyPointerAndScroll),
        runCheck("dynamic_resize_and_theme", ::verifyDynamicResizeAndTheme),
        runCheck("clean_teardown", ::verifyCleanTeardown),
        runCheck("stream_protocol_roundtrip", ::verifyStreamProtocolRoundTrip),
      )
    return Tier4SuiteResult(Collections.unmodifiableList(checks))
  }

  private fun runCheck(id: String, block: () -> Unit): Tier4CheckResult =
    try {
      block()
      Tier4CheckResult(id = id, passed = true)
    } catch (e: IllegalStateException) {
      Tier4CheckResult(id = id, passed = false, detail = e.message ?: "IllegalStateException")
    } catch (e: IllegalArgumentException) {
      Tier4CheckResult(id = id, passed = false, detail = e.message ?: "IllegalArgumentException")
    }

  private fun verifyFocusNavigation() = runBlocking {
    Tier4SessionHarness().use { harness ->
      harness.start(this, Tier4Fixtures.focusGridDocument())
      harness.sendInputAndAwaitFrame("\t")
      check(harness.focusedPropertyValue(Tier4Fixtures.LOOKUP_TOP_LEFT) == 1)
      harness.sendInputAndAwaitFrame("\t")
      check(harness.focusedPropertyValue(Tier4Fixtures.LOOKUP_TOP_RIGHT) == 1)
      check(harness.focusedPropertyValue(Tier4Fixtures.LOOKUP_DISABLED) == 0)
      harness.sendInputAndAwaitFrame("\u001B[Z")
      check(harness.focusedPropertyValue(Tier4Fixtures.LOOKUP_TOP_LEFT) == 1)
      harness.sendInputAndAwaitFrame("\u001B[B")
      check(harness.focusedPropertyValue(Tier4Fixtures.LOOKUP_BOTTOM_LEFT) == 1)
      harness.sendInputAndAwaitFrame("\u001B[13u")
      check(
        harness.actions == listOf(HostActionEvent.IdAction(Tier4Fixtures.ACTION_BOTTOM_LEFT, "")),
      )
      harness.stopAndJoin { harness.backend.pushEof() }
    }
  }

  private fun verifyPointerAndScroll() = runBlocking {
    Tier4SessionHarness().use { harness ->
      harness.start(this, Tier4Fixtures.pointerAndScrollDocument())
      val scrollColumn = harness.component(Tier4Fixtures.SCROLL_COLUMN_ID) as ColumnLayout
      harness.backend.pushInput("\u001B[<0;99;99M\u001B[<0;99;99m")
      harness.sendInputAndAwaitFrame("\u001B[<0;3;2M")
      harness.sendInputAndAwaitFrame("\u001B[<0;3;2m")
      check(harness.actions == listOf(HostActionEvent.IdAction(Tier4Fixtures.BUTTON_ACTION_ID, "")))
      harness.sendInputAndAwaitFrame("\u001B[<65;3;4M")
      check(scrollColumn.scrollY < 0f)
      harness.stopAndJoin { harness.backend.pushEof() }
    }
  }

  private fun verifyDynamicResizeAndTheme() = runBlocking {
    Tier4SessionHarness(
        initialSize = TerminalSize(columns = 20, rows = 8),
        initialTheme = TerminalTheme.LIGHT,
      )
      .use { harness ->
        harness.start(this, Tier4Fixtures.dynamicResizeAndThemeDocument())
        val box = harness.component(Tier4Fixtures.RESIZE_BOX_ID)
        harness.sendInputAndAwaitFrame("\u001B[48;10;30;160;240t")
        check(box.width == 240f && box.height == 160f)
        harness.performAndAwaitFrame { harness.backend.resize(25, 12, emitSignal = true) }
        check(
          harness.session.currentMetrics.columns == 25 && harness.session.currentMetrics.rows == 12,
        )
        harness.sendInputAndAwaitFrame("\u001B[?997;1n")
        check(
          harness.context().getColor(Tier4Fixtures.THEME_COLOR_ID) == Tier4Fixtures.DARK_THEME_ARGB,
        )
        harness.sendInputAndAwaitFrame("\u001B[?997;2n")
        check(
          harness.context().getColor(Tier4Fixtures.THEME_COLOR_ID) ==
            Tier4Fixtures.LIGHT_THEME_ARGB,
        )
        harness.stopAndJoin { harness.backend.pushEof() }
      }
  }

  private fun verifyCleanTeardown() = runBlocking {
    Tier4SessionHarness().use { harness ->
      harness.start(this, Tier4Fixtures.dynamicResizeAndThemeDocument())
      check(harness.backend.isRawMode)
      harness.stopAndJoin { harness.backend.pushInput("\u0003") }
      check(!harness.backend.isRawMode && harness.backend.rawModeTransitions == 2)
      val out = harness.backend.writtenText()
      check(out.contains("\u001B[<u") && out.contains("\u001B[0m\u001B[?25h\u001B[?1049l"))
    }
  }

  private fun verifyStreamProtocolRoundTrip() {
    val protocol =
      RcliPlayer.standard()
        .createStreamProtocol(initialViewport = EmbeddedViewport.of(columns = 20, rows = 8))
    val docB64 = Base64.getEncoder().encodeToString(Tier4Fixtures.focusGridDocument())
    val payload =
      listOf(
          StreamInboundMessage.LoadDocument(docB64),
          StreamInboundMessage.Resize(columns = 24, rows = 10),
          StreamInboundMessage.SetTheme("dark"),
          StreamInboundMessage.KeyEvent(key = "tab"),
          StreamInboundMessage.KeyEvent(key = "enter"),
          StreamInboundMessage.Shutdown,
        )
        .joinToString("\n", postfix = "\n") { StreamProtocol.encodeInbound(it) }
        .toByteArray()
    val output = ByteArrayOutputStream()
    protocol.serve(ByteArrayInputStream(payload), output)
    val outbound =
      output
        .toString(Charsets.UTF_8)
        .lineSequence()
        .filter { it.isNotBlank() }
        .map { streamDecoder.decodeFromString(StreamOutboundMessage.serializer(), it) }
        .toList()
    check(outbound.first() is StreamOutboundMessage.Ready)
    check(outbound.filterIsInstance<StreamOutboundMessage.CompatibilityReport>().size == 1)
    check(outbound.filterIsInstance<StreamOutboundMessage.Error>().isEmpty())
    val actions = outbound.filterIsInstance<StreamOutboundMessage.HostAction>()
    check(actions.map { it.actionId } == listOf(Tier4Fixtures.ACTION_TOP_LEFT))
  }
}
