package codes.ingram.rcli.lib

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.PaintContext
import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.core.RcProfiles
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.Header
import androidx.compose.remote.core.operations.Theme
import androidx.compose.remote.creation.RemoteComposeContext
import androidx.compose.remote.creation.RemoteComposeWriter
import androidx.compose.remote.creation.profile.Profile
import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.core.profile.TerminalProfile
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.CellGridSnapshot
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.TerminalSurfaceWriter
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class DocumentRendererTest {
  private val clock = TestClock()

  @Test
  fun renderFrame_textDocument_drawsItsText() {
    val frame = renderer("anchored_text", columns = 80, rows = 40).renderFrame().frame.grid

    assertThat(frame.columns).isEqualTo(80)
    assertThat(frame.rows).isEqualTo(40)
    assertThat(textOf(frame)).contains("Right top")
  }

  @Test
  fun renderFrame_clockAdvances_animatedDocumentChanges() {
    val renderer = renderer("color")
    val first = renderer.renderFrame()

    clock.advanceByMillis(500)

    assertThat(renderer.renderFrame().frame).isNotEqualTo(first.frame)
  }

  @Test
  fun renderFrame_clockStopped_frameIsUnchanged() {
    val renderer = renderer("color")

    assertThat(renderer.renderFrame().frame).isEqualTo(renderer.renderFrame().frame)
  }

  @Test
  fun constructor_malformedBytes_throwsDocumentException() {
    assertThrows<DocumentException> {
      DocumentRenderer("not a document".toByteArray(), TerminalMetrics(10, 5), clock)
    }
    assertThrows<DocumentException> {
      DocumentRenderer(ByteArray(0), TerminalMetrics(10, 5), clock)
    }
  }

  @Test
  fun constructor_documentFailsToInitialize_throwsDocumentException() {
    // Cut off inside an expression: it parses, and upstream rejects it while initializing.
    val truncated = testDocument("c_state_layout").copyOf(60)

    assertThrows<DocumentException> {
      DocumentRenderer(truncated, TerminalMetrics(10, 5), clock)
    }
  }

  @Test
  fun renderFrame_documentFailsToDraw_throwsDocumentException() {
    // One corrupt byte costs the state layout its children, which upstream only misses in layout.
    val corrupt = testDocument("c_state_layout").apply { this[119] = 127 }
    val renderer = DocumentRenderer(corrupt, TerminalMetrics(10, 5), clock)

    assertThrows<DocumentException> { renderer.renderFrame() }
  }

  @Test
  fun renderFrame_lightAndDarkThemes_adaptiveDocumentDiffers() {
    val adaptive = themedRectangle()
    val fixed = testDocument("c_box")

    assertThat(themed(adaptive, TerminalTheme.LIGHT))
      .isNotEqualTo(themed(adaptive, TerminalTheme.DARK))
    assertThat(themed(fixed, TerminalTheme.LIGHT)).isEqualTo(themed(fixed, TerminalTheme.DARK))
  }

  @Test
  fun renderFrame_customProfile_drawsWithItsPainter() {
    val metrics = TerminalMetrics(10, 5)
    val painted = mutableListOf<TerminalMetrics>()
    val standard = StandardTerminalProfile()
    val profile =
      object : TerminalProfile by standard {
        override fun createPaintContext(
          context: RemoteContext,
          metrics: TerminalMetrics,
          surface: TerminalSurfaceWriter,
        ): PaintContext {
          painted += metrics
          return standard.createPaintContext(context, metrics, surface)
        }
      }

    DocumentRenderer(testDocument("c_box"), metrics, clock, profile = profile).renderFrame()

    assertThat(painted).containsExactly(metrics)
  }

  @Test
  fun renderFrame_animatedAndSettledDocuments_onlyAnimatedAsksToRepaint() {
    assertThat(renderer("color").renderFrame().nextWakeDelayMs).isEqualTo(0L)
    assertThat(renderer("c_box").renderFrame().nextWakeDelayMs).isNull()
  }

  private fun renderer(name: String, columns: Int = 40, rows: Int = 20): DocumentRenderer =
    DocumentRenderer(testDocument(name), TerminalMetrics(columns, rows), clock)

  private fun themed(document: ByteArray, theme: TerminalTheme): CellGridSnapshot =
    DocumentRenderer(
        document,
        TerminalMetrics(40, 15),
        clock,
        theme,
      )
      .renderFrame()
      .frame
      .grid

  /** A rectangle drawn only for the dark theme, and one elsewhere only for the light theme. */
  private fun themedRectangle(): ByteArray {
    val profile =
      Profile(
        CoreDocument.getDocumentApiLevel(),
        RcProfiles.PROFILE_ANDROIDX,
        RcPlatformServices.None,
      ) { info, profile, callback ->
        RemoteComposeWriter(info, null, profile, callback)
      }
    return RemoteComposeContext(
        RemoteComposeWriter.HTag(Header.DOC_WIDTH, 240),
        RemoteComposeWriter.HTag(Header.DOC_HEIGHT, 140),
        profile = profile,
      ) {
        writer.rcPaint.setColor(0xFF666666.toInt()).commit()
        setTheme(Theme.DARK)
        drawRect(10f, 10f, 110f, 60f)
        setTheme(Theme.LIGHT)
        drawRect(120f, 70f, 220f, 120f)
        setTheme(Theme.UNSPECIFIED)
      }
      .buffer()
  }

  private fun textOf(frame: CellGridSnapshot): String =
    (0 until frame.rows).joinToString("\n") { row ->
      (0 until frame.columns).joinToString("") { col -> frame[col, row].grapheme }
    }
}

private fun testDocument(name: String): ByteArray =
  checkNotNull(DocumentRendererTest::class.java.getResource("/documents/$name.rc")).readBytes()
