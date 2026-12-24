package codes.ingram.rcli.core.player

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.TouchListener
import androidx.compose.remote.core.operations.ClickArea
import androidx.compose.remote.core.operations.HapticFeedback
import androidx.compose.remote.core.operations.TextData
import androidx.compose.remote.core.operations.layout.ClickModifierOperation
import androidx.compose.remote.core.operations.layout.Component
import androidx.compose.remote.core.operations.layout.ContainerEnd
import androidx.compose.remote.core.operations.layout.LayoutComponentContent
import androidx.compose.remote.core.operations.layout.RootLayoutComponent
import androidx.compose.remote.core.operations.layout.TouchCancelModifierOperation
import androidx.compose.remote.core.operations.layout.TouchDownModifierOperation
import androidx.compose.remote.core.operations.layout.managers.BoxLayout
import androidx.compose.remote.core.operations.layout.managers.ColumnLayout
import androidx.compose.remote.core.operations.layout.modifiers.HeightModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.HostActionMetadataOperation
import androidx.compose.remote.core.operations.layout.modifiers.HostActionOperation
import androidx.compose.remote.core.operations.layout.modifiers.HostNamedActionOperation
import androidx.compose.remote.core.operations.layout.modifiers.ScrollModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.WidthModifierOperation
import androidx.compose.remote.core.types.IntegerConstant
import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.events.MouseButton
import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class TerminalDocumentPlayerInputTest {
  @Test
  fun dispatchPointer_actionsClickAreasAndHaptics_dispatchesEveryCallbackExactlyOnce() {
    val actions = mutableListOf<HostActionEvent>()
    val haptics = mutableListOf<Int>()
    val player =
      TerminalDocumentPlayer(
        profile = RecordingProfile(),
        onHostAction = { actions.add(it) },
        onHaptic = { haptics.add(it) },
      )
    val bytes = encodeDocument { wb ->
      writeV8Header(wb, width = 160, height = 80)
      TextData.apply(wb, 42, "metaPayload")
      TextData.apply(wb, 43, "submitForm")
      TextData.apply(wb, 44, "clickAreaMeta")
      IntegerConstant.apply(wb, 45, 77)
      HapticFeedback.apply(wb, 3)
      ClickArea.apply(wb, 900, 0, 80f, 0f, 160f, 40f, 44)
      RootLayoutComponent.apply(wb, 1)
      BoxLayout.apply(wb, 2, -1, 0, 0)
      WidthModifierOperation.apply(wb, 0, 64f)
      HeightModifierOperation.apply(wb, 0, 32f)
      ClickModifierOperation.apply(wb)
      HostActionOperation.apply(wb, 101)
      HostActionMetadataOperation.apply(wb, 102, 42)
      HostNamedActionOperation.apply(wb, 43, HostNamedActionOperation.INT_TYPE, 45)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
    }

    player.setViewport(TerminalMetrics(columns = 20, rows = 5))
    player.load(bytes)
    player.renderFrame()

    assertThat(haptics).containsExactly(3)

    // Tap inside BoxLayout (cell 2,1 -> center (20, 24) inside [0..64)x[0..32)).
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 2, row = 1))
    val boxClicked =
      player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 2, row = 1))

    assertThat(boxClicked).isTrue()
    assertThat(actions)
      .containsExactly(
        HostActionEvent.IdAction(101, ""),
        HostActionEvent.IdAction(102, "metaPayload"),
        HostActionEvent.NamedAction("submitForm", 77),
      )
      .inOrder()

    // Tap inside ClickArea [80..160)x[0..40) via cell (12, 1) -> center (100, 24).
    actions.clear()
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 12, row = 1))
    val areaClicked =
      player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 12, row = 1))

    assertThat(areaClicked).isTrue()
    assertThat(actions).containsExactly(HostActionEvent.IdAction(900, "clickAreaMeta"))

    // Negative control: tapping outside both targets fires zero actions.
    actions.clear()
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 15, row = 4))
    val missed =
      player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 15, row = 4))
    assertThat(missed).isFalse()
    assertThat(actions).isEmpty()
  }

  @Test
  fun dispatchPointer_slopRightButtonCancelAndPixels_enforcesTapRules() {
    val actions = mutableListOf<HostActionEvent>()
    val player =
      TerminalDocumentPlayer(profile = RecordingProfile(), onHostAction = { actions.add(it) })
    assertThat(
        player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 0, row = 0)),
      )
      .isFalse()

    val bytes = encodeDocument { wb ->
      writeV8Header(wb, width = 160, height = 80)
      ClickArea.apply(wb, 50, 0, 0f, 0f, 40f, 40f, 0)
    }

    player.load(bytes)
    assertThat(
        player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 1, row = 1)),
      )
      .isFalse()

    player.setViewport(TerminalMetrics(columns = 20, rows = 5))
    player.renderFrame()

    // Drag beyond touch slop then return inside ClickArea -> must NOT fire click.
    player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.DOWN, col = 1, row = 1, pixelX = 10f, pixelY = 10f),
    )
    player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.MOVE, col = 5, row = 1, pixelX = 40f, pixelY = 10f),
    )
    player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.UP, col = 1, row = 1, pixelX = 10f, pixelY = 10f),
    )
    assertThat(actions).isEmpty()

    // Right-button click -> must NOT fire primary onClick.
    player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.DOWN, col = 1, row = 1, button = MouseButton.RIGHT),
    )
    player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.UP, col = 1, row = 1, button = MouseButton.RIGHT),
    )
    assertThat(actions).isEmpty()

    // CANCEL suppresses click.
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, col = 1, row = 1))
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.CANCEL, col = 1, row = 1))
    player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 1, row = 1))
    assertThat(actions).isEmpty()

    // Explicit pixel coordinates hit ClickArea even when cell (10, 4) is outside.
    player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.DOWN, col = 10, row = 4, pixelX = 20f, pixelY = 20f),
    )
    player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.UP, col = 10, row = 4, pixelX = 20f, pixelY = 20f),
    )
    assertThat(actions).containsExactly(HostActionEvent.IdAction(50, ""))
  }

  @Test
  fun dispatchPointer_hoverOrphanAndExtremeCoords_returnsFalseSafely() {
    val actions = mutableListOf<HostActionEvent>()
    val player =
      TerminalDocumentPlayer(profile = RecordingProfile(), onHostAction = { actions.add(it) })
    val bytes = encodeDocument { wb ->
      writeV8Header(wb, width = 160, height = 80)
      ClickArea.apply(wb, 50, 0, 0f, 0f, 40f, 40f, 0)
    }
    player.setViewport(
      TerminalMetrics(columns = 2, rows = 2, cellPixelWidth = 1e35f, cellPixelHeight = 1e35f),
    )
    player.load(bytes)
    player.renderFrame()

    // Passive hover MOVE and orphan UP/CANCEL without DOWN must return false without firing clicks.
    assertThat(
        player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.MOVE, col = 0, row = 0)),
      )
      .isFalse()
    assertThat(
        player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, col = 0, row = 0)),
      )
      .isFalse()
    assertThat(
        player.dispatchPointer(TerminalInputEvent.Pointer(PointerKind.CANCEL, col = 0, row = 0)),
      )
      .isFalse()

    // Coordinates overflowing to non-finite float values must return false safely.
    assertThat(
        player.dispatchPointer(
          TerminalInputEvent.Pointer(PointerKind.DOWN, col = Int.MAX_VALUE, row = 0),
        ),
      )
      .isFalse()
    assertThat(
        player.dispatchPointer(
          TerminalInputEvent.Pointer(
            PointerKind.SCROLL,
            col = 0,
            row = 0,
            scrollDeltaY = Int.MIN_VALUE,
          ),
        ),
      )
      .isFalse()
    assertThat(actions).isEmpty()
  }

  @Test
  fun dispatchPointer_scrollGestureAndZeroDelta_scrollsScrollableContainerOnly() {
    val player = TerminalDocumentPlayer(RecordingProfile())
    val bytes = encodeDocument { wb ->
      writeV8Header(wb, width = 160, height = 80)
      RootLayoutComponent.apply(wb, 1)
      ColumnLayout.apply(wb, 2, -1, 0, 0, 0f)
      WidthModifierOperation.apply(wb, 0, 80f)
      HeightModifierOperation.apply(wb, 0, 40f)
      ScrollModifierOperation.apply(wb, 0, 0f, 100f, 0f)
      ContainerEnd.apply(wb)
      LayoutComponentContent.apply(wb, 3)
      BoxLayout.apply(wb, 4, -1, 0, 0)
      WidthModifierOperation.apply(wb, 0, 80f)
      HeightModifierOperation.apply(wb, 0, 120f)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
    }

    player.setViewport(TerminalMetrics(columns = 20, rows = 5))
    player.load(bytes)
    player.renderFrame()

    assertThat(player.dumpLayoutTree())
      .contains("LAYOUT id=4 type=BoxLayout x=0.0 y=0.0 w=80.0 h=120.0 vis=VISIBLE")
    val column = player.activeDocument!!.getComponent(2) as ColumnLayout
    assertThat(column.scrollY).isEqualTo(0f)

    assertThat(
        player.dispatchPointer(
          TerminalInputEvent.Pointer(PointerKind.SCROLL, col = 1, row = 1, scrollDeltaY = 0),
        ),
      )
      .isFalse()
    assertThat(column.scrollY).isEqualTo(0f)

    val scrolledDown =
      player.dispatchPointer(
        TerminalInputEvent.Pointer(PointerKind.SCROLL, col = 1, row = 1, scrollDeltaY = 2),
      )
    assertThat(scrolledDown).isTrue()
    assertThat(column.scrollY).isEqualTo(-32f)

    val scrolledUp =
      player.dispatchPointer(
        TerminalInputEvent.Pointer(PointerKind.SCROLL, col = 1, row = 1, scrollDeltaY = -1),
      )
    assertThat(scrolledUp).isTrue()
    assertThat(column.scrollY).isEqualTo(-16f)

    // Negative control: scroll outside scrollable column returns false and leaves offset unchanged.
    assertThat(
        player.dispatchPointer(
          TerminalInputEvent.Pointer(PointerKind.SCROLL, col = 18, row = 4, scrollDeltaY = 2),
        ),
      )
      .isFalse()
    assertThat(column.scrollY).isEqualTo(-16f)
  }

  @Test
  fun dispatchPointer_buttonMismatchAndOverlappingDown_enforcesButtonAndCancelsPrior() {
    val actions = mutableListOf<HostActionEvent>()
    val player =
      TerminalDocumentPlayer(profile = RecordingProfile(), onHostAction = { actions.add(it) })
    val bytes = encodeDocument { wb ->
      writeV8Header(wb, width = 160, height = 80)
      RootLayoutComponent.apply(wb, 1)
      BoxLayout.apply(wb, 2, -1, 0, 0)
      WidthModifierOperation.apply(wb, 0, 64f)
      HeightModifierOperation.apply(wb, 0, 32f)
      TouchDownModifierOperation.apply(wb)
      HostActionOperation.apply(wb, 201)
      ContainerEnd.apply(wb)
      TouchCancelModifierOperation.apply(wb)
      HostActionOperation.apply(wb, 202)
      ContainerEnd.apply(wb)
      ClickModifierOperation.apply(wb)
      HostActionOperation.apply(wb, 203)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
      ContainerEnd.apply(wb)
    }

    player.setViewport(TerminalMetrics(columns = 20, rows = 5))
    player.load(bytes)
    player.renderFrame()

    // Button mismatch: DOWN(LEFT) + UP(RIGHT) returns false without firing click;
    // subsequent UP(LEFT) completes the intact gesture and fires click.
    player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.DOWN, col = 1, row = 1, button = MouseButton.LEFT),
    )
    assertThat(
        player.dispatchPointer(
          TerminalInputEvent.Pointer(PointerKind.UP, col = 1, row = 1, button = MouseButton.RIGHT),
        ),
      )
      .isFalse()
    assertThat(actions).containsExactly(HostActionEvent.IdAction(201, ""))

    assertThat(
        player.dispatchPointer(
          TerminalInputEvent.Pointer(PointerKind.UP, col = 1, row = 1, button = MouseButton.LEFT),
        ),
      )
      .isTrue()
    assertThat(actions)
      .containsExactly(HostActionEvent.IdAction(201, ""), HostActionEvent.IdAction(203, ""))
      .inOrder()

    // Legacy X10 release (MouseButton.NONE) still completes an active LEFT press.
    actions.clear()
    player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.DOWN, col = 1, row = 1, button = MouseButton.LEFT),
    )
    assertThat(
        player.dispatchPointer(
          TerminalInputEvent.Pointer(PointerKind.UP, col = 1, row = 1, button = MouseButton.NONE),
        ),
      )
      .isTrue()
    assertThat(actions)
      .containsExactly(HostActionEvent.IdAction(201, ""), HostActionEvent.IdAction(203, ""))
      .inOrder()

    // Overlapping DOWN emits touchCancel on the previous active gesture before starting the next.
    actions.clear()
    player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.DOWN, col = 1, row = 1, button = MouseButton.LEFT),
    )
    player.dispatchPointer(
      TerminalInputEvent.Pointer(PointerKind.DOWN, col = 1, row = 1, button = MouseButton.LEFT),
    )
    assertThat(actions)
      .containsExactly(
        HostActionEvent.IdAction(201, ""),
        HostActionEvent.IdAction(202, ""),
        HostActionEvent.IdAction(201, ""),
      )
      .inOrder()
  }

  @Test
  fun dispatchPointer_extremeFinitePixelDeltas_emitsFiniteUpAndCancelDeltas() {
    val player = TerminalDocumentPlayer(RecordingProfile())
    val bytes = encodeDocument { wb -> writeV8Header(wb, width = 160, height = 80) }
    player.setViewport(TerminalMetrics(columns = 20, rows = 5))
    player.load(bytes)
    player.renderFrame()

    val observedUpDeltas = mutableListOf<Pair<Float, Float>>()
    player.activeDocument!!.addTouchListener(
      object : TouchListener {
        override fun touchDown(context: RemoteContext, x: Float, y: Float) = Unit

        override fun touchDrag(context: RemoteContext, x: Float, y: Float) = Unit

        override fun touchUp(context: RemoteContext, x: Float, y: Float, dx: Float, dy: Float) {
          observedUpDeltas.add(dx to dy)
        }

        override fun setComponent(component: Component?) = Unit
      },
    )

    player.dispatchPointer(
      TerminalInputEvent.Pointer(
        PointerKind.DOWN,
        col = 0,
        row = 0,
        pixelX = Float.MAX_VALUE,
        pixelY = Float.MAX_VALUE,
      ),
    )
    player.dispatchPointer(
      TerminalInputEvent.Pointer(
        PointerKind.UP,
        col = 0,
        row = 0,
        pixelX = -Float.MAX_VALUE,
        pixelY = -Float.MAX_VALUE,
      ),
    )
    assertThat(observedUpDeltas).containsExactly(-Float.MAX_VALUE to -Float.MAX_VALUE)

    // Verify PointerGestureTracker.handleCancel also clamps opposite-extreme finite deltas.
    val observedCancelDeltas = mutableListOf<Pair<Float, Float>>()
    val recordingDoc =
      object : CoreDocument() {
        override fun touchCancel(
          context: RemoteContext,
          x: Float,
          y: Float,
          dx: Float,
          dy: Float,
        ): Boolean {
          observedCancelDeltas.add(dx to dy)
          return true
        }
      }
    val tracker = PointerGestureTracker()
    val metrics = TerminalMetrics(columns = 20, rows = 5)
    tracker.dispatch(
      TerminalInputEvent.Pointer(
        PointerKind.DOWN,
        col = 0,
        row = 0,
        pixelX = -Float.MAX_VALUE,
        pixelY = -Float.MAX_VALUE,
      ),
      recordingDoc,
      player.activeContext!!,
      metrics,
    )
    assertThat(
        tracker.dispatch(
          TerminalInputEvent.Pointer(
            PointerKind.CANCEL,
            col = 0,
            row = 0,
            pixelX = Float.MAX_VALUE,
            pixelY = Float.MAX_VALUE,
          ),
          recordingDoc,
          player.activeContext!!,
          metrics,
        ),
      )
      .isTrue()
    assertThat(observedCancelDeltas).containsExactly(Float.MAX_VALUE to Float.MAX_VALUE)
  }
}
