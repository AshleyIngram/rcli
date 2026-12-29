package codes.ingram.rcli.core.player

import androidx.compose.remote.core.Operations
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.WireBuffer
import androidx.compose.remote.core.operations.FloatExpression
import androidx.compose.remote.core.operations.RootContentBehavior
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class TerminalDocumentPlayerSizingScaleTest {
  private val defaultMetrics =
    TerminalMetrics(
      columns = 60,
      rows = 24,
      cellPixelWidth = 10f,
      cellPixelHeight = 20f,
      density = 1f,
    )

  @Test
  fun renderFrame_sizingScaleDocument_preservesNominalWindowDimensionsAcrossResizeAndLoadOrder() {
    val scaleDoc =
      encodeV6RootBehaviorDocument(
        width = 300,
        height = 300,
        sizing = RootContentBehavior.SIZING_SCALE,
      )

    // setViewport() before load(): viewport stays 600x480 while RemoteComposeState stays 300x300.
    val player = TerminalDocumentPlayer(RecordingProfile())
    player.setViewport(defaultMetrics)
    player.load(scaleDoc)
    player.renderFrame()
    assertThat(player.activeContext!!.mWidth).isEqualTo(600f)
    assertThat(player.activeContext!!.mHeight).isEqualTo(480f)
    assertThat(player.activeContext!!.getFloat(RemoteContext.ID_WINDOW_WIDTH)).isEqualTo(300f)
    assertThat(player.activeContext!!.getFloat(RemoteContext.ID_WINDOW_HEIGHT)).isEqualTo(300f)
    assertThat(player.snapshotState()[50]).isEqualTo(300f)
    assertThat(player.snapshotState()[51]).isEqualTo(300f)

    // Resizing via setViewport() after load() updates viewport pixels while preserving nominal
    // size.
    val resizedMetrics = defaultMetrics.copy(columns = 80, rows = 30)
    player.setViewport(resizedMetrics)
    assertThat(player.activeContext!!.mWidth).isEqualTo(800f)
    assertThat(player.activeContext!!.mHeight).isEqualTo(600f)
    assertThat(player.activeContext!!.getFloat(RemoteContext.ID_WINDOW_WIDTH)).isEqualTo(300f)
    assertThat(player.activeContext!!.getFloat(RemoteContext.ID_WINDOW_HEIGHT)).isEqualTo(300f)
    player.renderFrame()
    assertThat(player.snapshotState()[50]).isEqualTo(300f)
    assertThat(player.snapshotState()[51]).isEqualTo(300f)

    // load() before setViewport() also preserves nominal window dimensions.
    val loadFirstPlayer = TerminalDocumentPlayer(RecordingProfile())
    loadFirstPlayer.load(scaleDoc)
    loadFirstPlayer.setViewport(defaultMetrics)
    assertThat(loadFirstPlayer.activeContext!!.getFloat(RemoteContext.ID_WINDOW_WIDTH))
      .isEqualTo(300f)
    assertThat(loadFirstPlayer.activeContext!!.getFloat(RemoteContext.ID_WINDOW_HEIGHT))
      .isEqualTo(300f)
    loadFirstPlayer.renderFrame()
    assertThat(loadFirstPlayer.snapshotState()[50]).isEqualTo(300f)
    assertThat(loadFirstPlayer.snapshotState()[51]).isEqualTo(300f)
  }

  @Test
  fun renderFrame_sizingLayoutOrZeroHeaderDimensions_usesViewportWindowDimensions() {
    val player = TerminalDocumentPlayer(RecordingProfile())
    player.setViewport(defaultMetrics)

    // Negative control 1: SIZING_LAYOUT uses full viewport pixel dimensions.
    val layoutDoc =
      encodeV6RootBehaviorDocument(
        width = 300,
        height = 300,
        sizing = RootContentBehavior.SIZING_LAYOUT,
        mode = RootContentBehavior.LAYOUT_MATCH_PARENT,
      )
    player.load(layoutDoc)
    player.renderFrame()
    assertThat(player.activeContext!!.getFloat(RemoteContext.ID_WINDOW_WIDTH)).isEqualTo(600f)
    assertThat(player.activeContext!!.getFloat(RemoteContext.ID_WINDOW_HEIGHT)).isEqualTo(480f)
    assertThat(player.snapshotState()[50]).isEqualTo(600f)
    assertThat(player.snapshotState()[51]).isEqualTo(480f)

    // Negative control 2: SIZING_SCALE with non-positive header dimensions falls back to viewport.
    val zeroHeaderScaleDoc =
      encodeV6RootBehaviorDocument(width = 0, height = 0, sizing = RootContentBehavior.SIZING_SCALE)
    player.load(zeroHeaderScaleDoc)
    player.renderFrame()
    assertThat(player.activeContext!!.getFloat(RemoteContext.ID_WINDOW_WIDTH)).isEqualTo(600f)
    assertThat(player.activeContext!!.getFloat(RemoteContext.ID_WINDOW_HEIGHT)).isEqualTo(480f)
  }

  private fun encodeV6RootBehaviorDocument(
    width: Int,
    height: Int,
    sizing: Int,
    mode: Int = RootContentBehavior.SCALE_FILL_BOUNDS,
  ): ByteArray = encodeDocument { wb ->
    writeV6Header(wb, width = width, height = height)
    RootContentBehavior.apply(
      wb,
      RootContentBehavior.NONE,
      RootContentBehavior.ALIGNMENT_CENTER,
      sizing,
      mode,
    )
    FloatExpression.apply(wb, 50, floatArrayOf(RemoteContext.FLOAT_WINDOW_WIDTH), null)
    FloatExpression.apply(wb, 51, floatArrayOf(RemoteContext.FLOAT_WINDOW_HEIGHT), null)
  }

  private fun writeV6Header(wb: WireBuffer, width: Int, height: Int) {
    wb.start(Operations.HEADER)
    wb.writeInt(1)
    wb.writeInt(0)
    wb.writeInt(0)
    wb.writeInt(width)
    wb.writeInt(height)
    wb.writeLong(0L)
  }
}
