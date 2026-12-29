package codes.ingram.rcli.demos.navigation

/**
 * Host-level navigation intent derived from keyboard input ([DemoKeyBindings]) or menu clicks
 * ([DemoMenuActions]).
 */
internal sealed interface NavIntent {
  /** Moves the menu highlight by [delta] rows, clamped to `[0, lastIndex]`. */
  data class MoveSelection(val delta: Int) : NavIntent

  /** Jumps the menu highlight to the first item (`0`). */
  data object SelectFirst : NavIntent

  /** Jumps the menu highlight to the last item (`lastIndex`). */
  data object SelectLast : NavIntent

  /** Opens the highlighted child (category pushes [NavFrame.Menu], demo pushes [NavFrame.Demo]). */
  data object ActivateSelected : NavIntent

  /** Opens direct child [nodeId] of the current menu (pointer click); ignored if not a child. */
  data class Open(val nodeId: String) : NavIntent

  /** Pops one frame from the back-stack; no-op at the root menu. */
  data object Back : NavIntent

  /** Requests clean host exit from any screen; terminal once set. */
  data object Quit : NavIntent
}
