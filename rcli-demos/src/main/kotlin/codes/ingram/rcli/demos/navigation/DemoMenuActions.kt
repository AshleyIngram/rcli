package codes.ingram.rcli.demos.navigation

import codes.ingram.rcli.core.events.HostActionEvent

/** Named-[HostActionEvent] protocol between the `.rc` menu document and [DemoNavigator]. */
internal object DemoMenuActions {
  const val OPEN_PREFIX: String = "rcli-demos.menu.open:"
  const val BACK: String = "rcli-demos.menu.back"
  const val QUIT: String = "rcli-demos.menu.quit"

  /** Encodes a menu row click action name for [nodeId]. */
  fun open(nodeId: String): String {
    require(nodeId.isNotBlank()) { "nodeId must not be blank" }
    return OPEN_PREFIX + nodeId
  }

  /**
   * Parses menu-originated [HostActionEvent]s into [NavIntent]s. Returns `null` for non-menu
   * actions (such as demo-specific host actions or numeric [HostActionEvent.IdAction]s).
   */
  fun intentFor(event: HostActionEvent): NavIntent? {
    val named = event as? HostActionEvent.NamedAction ?: return null
    return when {
      named.name == BACK -> NavIntent.Back
      named.name == QUIT -> NavIntent.Quit
      named.name.startsWith(OPEN_PREFIX) -> {
        val nodeId = named.name.removePrefix(OPEN_PREFIX)
        if (nodeId.isNotBlank()) NavIntent.Open(nodeId) else null
      }
      else -> null
    }
  }
}
