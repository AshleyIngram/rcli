package codes.ingram.rcli.demos.navigation

import codes.ingram.rcli.core.events.HostActionEvent
import com.google.common.truth.Truth.assertThat
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.Test

class DemoMenuActionsTest {
  @Test
  fun intentFor_openActionName_roundTripsNodeId() {
    val actionName = DemoMenuActions.open("layouts-adaptive")
    assertThat(actionName).isEqualTo("${DemoMenuActions.OPEN_PREFIX}layouts-adaptive")

    val parsed = DemoMenuActions.intentFor(HostActionEvent.NamedAction(actionName, value = null))
    assertThat(parsed).isEqualTo(NavIntent.Open("layouts-adaptive"))

    val parsedWithValue =
      DemoMenuActions.intentFor(HostActionEvent.NamedAction(actionName, value = 42))
    assertThat(parsedWithValue).isEqualTo(NavIntent.Open("layouts-adaptive"))
  }

  @Test
  fun intentFor_backAndQuitNames_mapsToBackAndQuit() {
    assertThat(DemoMenuActions.intentFor(HostActionEvent.NamedAction(DemoMenuActions.BACK, null)))
      .isEqualTo(NavIntent.Back)
    assertThat(DemoMenuActions.intentFor(HostActionEvent.NamedAction(DemoMenuActions.QUIT, null)))
      .isEqualTo(NavIntent.Quit)
  }

  @Test
  fun intentFor_foreignDemoActionNames_returnsNull() {
    val foreignNames = listOf("media_next", "counter_reset", "submit_form", "focus_tile_1", "")
    for (name in foreignNames) {
      assertThat(DemoMenuActions.intentFor(HostActionEvent.NamedAction(name, null))).isNull()
    }
  }

  @Test
  fun intentFor_idActionOrBlankOpenSuffix_returnsNull() {
    assertThat(DemoMenuActions.intentFor(HostActionEvent.IdAction(id = 1, metadata = "back")))
      .isNull()
    assertThat(
        DemoMenuActions.intentFor(HostActionEvent.NamedAction(DemoMenuActions.OPEN_PREFIX, null)),
      )
      .isNull()
    assertThat(
        DemoMenuActions.intentFor(
          HostActionEvent.NamedAction("${DemoMenuActions.OPEN_PREFIX}   ", null),
        ),
      )
      .isNull()
    assertFailsWith<IllegalArgumentException> { DemoMenuActions.open("") }
    assertFailsWith<IllegalArgumentException> { DemoMenuActions.open("   ") }
  }
}
