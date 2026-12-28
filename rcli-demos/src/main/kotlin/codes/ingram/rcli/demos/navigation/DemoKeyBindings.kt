package codes.ingram.rcli.demos.navigation

import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.KeyEventType
import codes.ingram.rcli.core.events.KeyModifiers
import codes.ingram.rcli.core.events.TerminalInputEvent

/**
 * Maps `:rcli-core` keyboard events to host-level [NavIntent]s; `null` means the host should
 * forward the key event to the active RemoteCompose player.
 */
internal object DemoKeyBindings {
  private val CTRL_ONLY = KeyModifiers(ctrl = true)
  private val SHIFT_ONLY = KeyModifiers(shift = true)

  private val KEY_C = KeyCode.Char('c'.code)
  private val KEY_H = KeyCode.Char('h'.code)
  private val KEY_J = KeyCode.Char('j'.code)
  private val KEY_K = KeyCode.Char('k'.code)
  private val KEY_L = KeyCode.Char('l'.code)
  private val KEY_Q = KeyCode.Char('q'.code)
  private val KEY_SPACE = KeyCode.Char(' '.code)

  /**
   * Returns a [NavIntent] if [event] should be intercepted by the demo host on [screen], or `null`
   * to forward it to the player. When [textInputActive] is `true` on a [DemoScreen.Demo], `Esc` is
   * forwarded to the active text input session rather than navigating back.
   */
  fun intentFor(
    event: TerminalInputEvent.Key,
    screen: DemoScreen,
    textInputActive: Boolean,
  ): NavIntent? {
    if (event.type == KeyEventType.RELEASE) return null
    if (isGlobalQuit(event)) return NavIntent.Quit
    return when (screen) {
      is DemoScreen.Menu -> menuIntent(event)
      is DemoScreen.Demo -> demoIntent(event, textInputActive)
    }
  }

  private fun isGlobalQuit(event: TerminalInputEvent.Key): Boolean =
    event.type == KeyEventType.PRESS &&
      event.modifiers == CTRL_ONLY &&
      (event.code == KEY_Q || event.code == KEY_C)

  private fun menuIntent(event: TerminalInputEvent.Key): NavIntent? =
    menuMovementIntent(event)
      ?: if (event.type == KeyEventType.PRESS) menuActionIntent(event) else null

  private fun menuMovementIntent(event: TerminalInputEvent.Key): NavIntent? =
    when (event.modifiers) {
      KeyModifiers.NONE ->
        when (event.code) {
          KeyCode.Up,
          KEY_K -> NavIntent.MoveSelection(-1)
          KeyCode.Down,
          KEY_J,
          KeyCode.Tab -> NavIntent.MoveSelection(1)
          KeyCode.Home -> NavIntent.SelectFirst
          KeyCode.End -> NavIntent.SelectLast
          else -> null
        }
      SHIFT_ONLY -> if (event.code == KeyCode.Tab) NavIntent.MoveSelection(-1) else null
      else -> null
    }

  private fun menuActionIntent(event: TerminalInputEvent.Key): NavIntent? {
    if (event.modifiers != KeyModifiers.NONE) return null
    return when (event.code) {
      KeyCode.Enter,
      KeyCode.Right,
      KEY_SPACE,
      KEY_L -> NavIntent.ActivateSelected
      KeyCode.Escape,
      KeyCode.Backspace,
      KeyCode.Left,
      KEY_H -> NavIntent.Back
      KEY_Q -> NavIntent.Quit
      else -> null
    }
  }

  private fun demoIntent(event: TerminalInputEvent.Key, textInputActive: Boolean): NavIntent? {
    if (textInputActive || event.type != KeyEventType.PRESS) return null
    return if (event.modifiers == KeyModifiers.NONE && event.code == KeyCode.Escape) {
      NavIntent.Back
    } else {
      null
    }
  }
}
