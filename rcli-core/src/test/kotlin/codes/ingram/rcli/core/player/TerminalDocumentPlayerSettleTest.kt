package codes.ingram.rcli.core.player

import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.ComponentValue
import androidx.compose.remote.core.operations.ConditionalOperations
import androidx.compose.remote.core.operations.DrawRect
import androidx.compose.remote.core.operations.FloatExpression
import androidx.compose.remote.core.operations.MatrixScale
import androidx.compose.remote.core.operations.Theme
import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.layout.CanvasContent
import androidx.compose.remote.core.operations.layout.ContainerEnd
import androidx.compose.remote.core.operations.layout.LayoutComponentContent
import androidx.compose.remote.core.operations.layout.RootLayoutComponent
import androidx.compose.remote.core.operations.layout.managers.BoxLayout
import androidx.compose.remote.core.operations.layout.managers.CanvasLayout
import androidx.compose.remote.core.operations.layout.modifiers.DimensionModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.HeightModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.WidthModifierOperation
import androidx.compose.remote.core.operations.utilities.AnimatedFloatExpression
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class TerminalDocumentPlayerSettleTest {
  private val defaultMetrics =
    TerminalMetrics(
      columns = 60,
      rows = 24,
      cellPixelWidth = 10f,
      cellPixelHeight = 20f,
      density = 1f,
    )

  @Test
  fun renderFrame_componentValueChainedConditionalOperations_settlesScaleAndDrawsOnFirstFrame() {
    val profile = RecordingProfile()
    val player = TerminalDocumentPlayer(profile)
    player.setViewport(defaultMetrics)
    player.load(encodeMazeStyleComponentValueDocument())

    player.renderFrame()
    val paintContext = checkNotNull(profile.lastPaintContext)
    val scale = checkNotNull(paintContext.lastMatrixScale)
    assertThat(scale[0]).isWithin(0.0001f).of(0.6f)
    assertThat(scale[1]).isWithin(0.0001f).of(0.476f)
    assertThat(paintContext.lastDrawRect).isEqualTo(floatArrayOf(0f, 0f, 600f, 476f))
    // Settling must keep animations disabled during initial viewport measure.
    assertThat(paintContext.lastPaintAnimationEnabled).isFalse()

    // Subsequent frame with unchanged viewport must execute a single paint pass.
    val resetsAfterFirstFrame = paintContext.resetCalls
    player.renderFrame()
    assertThat(paintContext.resetCalls).isEqualTo(resetsAfterFirstFrame + 1)
    assertThat(paintContext.lastPaintAnimationEnabled).isTrue()

    // Resizing via setViewport() must also settle the full chain on the first post-resize frame.
    player.setViewport(defaultMetrics.copy(columns = 80, rows = 30))
    player.renderFrame()
    val resizedPaintContext = checkNotNull(profile.lastPaintContext)
    val resizedScale = checkNotNull(resizedPaintContext.lastMatrixScale)
    assertThat(resizedScale[0]).isWithin(0.0001f).of(0.8f)
    assertThat(resizedScale[1]).isWithin(0.0001f).of(0.596f)
    assertThat(resizedPaintContext.lastDrawRect).isEqualTo(floatArrayOf(0f, 0f, 800f, 596f))
  }

  @Test
  fun renderFrame_transientPassOneRepaintDuringSettle_doesNotLeakIntoSettledResult() {
    val profile = RecordingProfile()
    val player = TerminalDocumentPlayer(profile)
    player.setViewport(defaultMetrics)
    player.load(encodeMazeStyleComponentValueDocument())
    val paintContext = checkNotNull(profile.lastPaintContext)
    paintContext.requestRepaintOnNextDraw = true

    val result = player.renderFrame()

    assertThat(paintContext.resetCalls).isGreaterThan(1)
    assertThat(result.needsRepaint).isFalse()
    assertThat(result.nextWakeDelayMs).isNull()
  }

  @Test
  fun renderFrame_staticDocumentWithoutDirtyVariables_executesSinglePaintPass() {
    val profile = RecordingProfile()
    val player = TerminalDocumentPlayer(profile)
    val staticDoc = encodeDocument { wb ->
      writeV8Header(wb, width = 600, height = 480)
      RootLayoutComponent.apply(wb, 1)
      BoxLayout.apply(wb, 2, -1, 0, 0)
      WidthModifierOperation.apply(wb, DimensionModifierOperation.Type.EXACT.ordinal, 120f)
      HeightModifierOperation.apply(wb, DimensionModifierOperation.Type.EXACT.ordinal, 80f)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
      DrawRect.apply(wb, 0f, 0f, 120f, 80f)
    }

    player.setViewport(defaultMetrics)
    player.load(staticDoc)
    player.renderFrame()

    val paintContext = checkNotNull(profile.lastPaintContext)
    assertThat(paintContext.resetCalls).isEqualTo(1)
    assertThat(paintContext.lastDrawRect).isEqualTo(floatArrayOf(0f, 0f, 120f, 80f))
  }

  @Test
  fun renderFrame_themeSkippedConditionalDirtyOp_terminatesAtFixedPointWithoutExceedingCap() {
    val profile = RecordingProfile()
    val player = TerminalDocumentPlayer(profile)
    val themedDoc = encodeDocument { wb ->
      writeV8Header(wb, width = 600, height = 480)
      Theme.apply(wb, Theme.LIGHT)
      ConditionalOperations.apply(wb, ConditionalOperations.TYPE_GT, 1f, 0f)
      FloatExpression.apply(
        wb,
        60,
        floatArrayOf(RemoteContext.FLOAT_WINDOW_WIDTH, 2f, AnimatedFloatExpression.DIV),
        null,
      )
      ContainerEnd.apply(wb)
      Theme.apply(wb, Theme.UNSPECIFIED)
      DrawRect.apply(wb, 0f, 0f, 40f, 20f)
    }

    player.setTheme(TerminalTheme.DARK)
    player.load(themedDoc)
    player.setViewport(defaultMetrics)
    val conditional =
      checkNotNull(
        player.activeDocument?.operations?.filterIsInstance<ConditionalOperations>()?.single(),
      )
    val skippedChild = conditional.list.single()
    skippedChild.markDirty()
    player.renderFrame()

    val paintContext = checkNotNull(profile.lastPaintContext)
    // Pass 1 leaves the theme-skipped op dirty; Pass 2 sees the identical dirty set and breaks
    // at fixed point without exhausting the 4-pass settle cap.
    assertThat(skippedChild.isDirty).isTrue()
    assertThat(paintContext.resetCalls).isEqualTo(2)
    assertThat(paintContext.lastDrawRect).isEqualTo(floatArrayOf(0f, 0f, 40f, 20f))
  }

  private fun encodeMazeStyleComponentValueDocument(): ByteArray = encodeDocument { wb ->
    writeV8Header(wb, width = 600, height = 480)
    RootLayoutComponent.apply(wb, 1)
    CanvasLayout.apply(wb, 2, -1)
    WidthModifierOperation.apply(
      wb,
      DimensionModifierOperation.Type.EXACT.ordinal,
      RemoteContext.FLOAT_WINDOW_WIDTH,
    )
    HeightModifierOperation.apply(
      wb,
      DimensionModifierOperation.Type.EXACT.ordinal,
      RemoteContext.FLOAT_WINDOW_HEIGHT,
    )
    LayoutComponentContent.apply(wb, -6)
    CanvasContent.apply(wb, -7)
    ComponentValue.apply(wb, ComponentValue.WIDTH, -7, 43)
    ComponentValue.apply(wb, ComponentValue.HEIGHT, -7, 44)
    ConditionalOperations.apply(wb, ConditionalOperations.TYPE_GT, Utils.asNan(43), 10f)
    FloatExpression.apply(
      wb,
      45,
      floatArrayOf(Utils.asNan(44), 4f, AnimatedFloatExpression.SUB),
      null,
    )
    FloatExpression.apply(
      wb,
      48,
      floatArrayOf(Utils.asNan(43), 1000f, AnimatedFloatExpression.DIV),
      null,
    )
    FloatExpression.apply(
      wb,
      49,
      floatArrayOf(Utils.asNan(45), 1000f, AnimatedFloatExpression.DIV),
      null,
    )
    MatrixScale.apply(wb, Utils.asNan(48), Utils.asNan(49), Float.NaN, Float.NaN)
    DrawRect.apply(wb, 0f, 0f, Utils.asNan(43), Utils.asNan(45))
    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)
  }
}
