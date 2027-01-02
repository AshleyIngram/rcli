package codes.ingram.rcli.core.player

import androidx.compose.remote.core.RcProfiles
import androidx.compose.remote.core.operations.layout.ContainerEnd
import androidx.compose.remote.core.operations.layout.LayoutComponentContent
import androidx.compose.remote.core.operations.layout.PropertyBundleModifierOperation
import androidx.compose.remote.core.operations.layout.RootLayoutComponent
import androidx.compose.remote.core.operations.layout.managers.BoxLayout
import androidx.compose.remote.core.operations.layout.managers.ColumnLayout
import androidx.compose.remote.core.operations.layout.modifiers.HeightModifierOperation
import androidx.compose.remote.core.operations.layout.modifiers.WidthModifierOperation
import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.surface.TerminalMetrics
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class TerminalDocumentPlayerFocusTest {
  @Test
  fun focusedComponentId_beforeLoadDuringTabTraversalAndOnReload_tracksFocusedComponent() {
    val player = TerminalDocumentPlayer(RecordingProfile())
    player.setViewport(TerminalMetrics(columns = 40, rows = 10))

    // Negative control: null before load().
    assertThat(player.focusedComponentId).isNull()

    val doc = encodeTwoFocusableBoxesDocument()
    player.load(doc)
    player.renderFrame()
    // Negative control: null before any component receives focus.
    assertThat(player.focusedComponentId).isNull()

    // First Tab focuses the first box; second Tab advances to the second box.
    player.dispatchKey(TerminalInputEvent.Key(KeyCode.Tab))
    assertThat(player.focusedComponentId).isEqualTo(10)

    player.dispatchKey(TerminalInputEvent.Key(KeyCode.Tab))
    assertThat(player.focusedComponentId).isEqualTo(20)

    // Reloading resets focus back to null.
    player.load(doc)
    player.renderFrame()
    assertThat(player.focusedComponentId).isNull()
  }

  @Test
  fun focusedComponentId_documentWithoutFocusableComponents_remainsNullOnTab() {
    val player = TerminalDocumentPlayer(RecordingProfile())
    player.setViewport(TerminalMetrics(columns = 40, rows = 10))
    player.load(encodeResponsiveViewportBoxDocument())
    player.renderFrame()

    player.dispatchKey(TerminalInputEvent.Key(KeyCode.Tab))
    assertThat(player.focusedComponentId).isNull()
  }

  private fun encodeTwoFocusableBoxesDocument(): ByteArray = encodeDocument { wb ->
    writeV8Header(
      wb,
      width = 160,
      height = 128,
      profiles = RcProfiles.PROFILE_ANDROIDX or RcProfiles.PROFILE_EXPERIMENTAL,
    )
    RootLayoutComponent.apply(wb, 1)
    ColumnLayout.apply(wb, 2, -1, 0, 0, 0f)
    LayoutComponentContent.apply(wb, 3)

    BoxLayout.apply(wb, 10, -1, 0, 0)
    WidthModifierOperation.apply(wb, 0, 64f)
    HeightModifierOperation.apply(wb, 0, 32f)
    PropertyBundleModifierOperation.apply(wb, 100, -1, intArrayOf(1, 34), intArrayOf(0, 1))
    ContainerEnd.apply(wb)

    BoxLayout.apply(wb, 20, -1, 0, 0)
    WidthModifierOperation.apply(wb, 0, 64f)
    HeightModifierOperation.apply(wb, 0, 32f)
    PropertyBundleModifierOperation.apply(wb, 200, -1, intArrayOf(1, 34), intArrayOf(0, 1))
    ContainerEnd.apply(wb)

    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)
    ContainerEnd.apply(wb)
  }
}
