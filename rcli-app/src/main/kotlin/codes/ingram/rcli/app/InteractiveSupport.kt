package codes.ingram.rcli.app

import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.ansi.emit.StandardFrameEmitter
import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.KeyEventType
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellAttrs
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalFrameEmitter
import codes.ingram.rcli.kitty.KittyFrameEmitter
import codes.ingram.rcli.kitty.KittyFrameEmitterConfig
import codes.ingram.rcli.kitty.KittyTerminalProfile
import codes.ingram.rcli.lib.RcliTerminalApp
import codes.ingram.rcli.tty.TerminalCapabilities
import codes.ingram.rcli.tty.TerminalRenderer
import codes.ingram.rcli.tty.TerminalRendererFactory
import codes.ingram.rcli.tty.TerminalSessionMode
import java.util.concurrent.atomic.AtomicBoolean

internal const val DEFAULT_INLINE_ROWS: Int = 12
internal const val HUD_VARIABLE_NAME: String = "rcli.debugHud"

internal fun resolveOptionalTheme(name: String): TerminalTheme? =
  when (name.lowercase()) {
    "light" -> TerminalTheme.LIGHT
    "dark" -> TerminalTheme.DARK
    else -> null
  }

internal fun resolveSessionMode(inline: Boolean, rows: Int?): TerminalSessionMode =
  if (inline) {
    TerminalSessionMode.Inline(rows = rows ?: DEFAULT_INLINE_ROWS)
  } else {
    TerminalSessionMode.Fullscreen
  }

internal fun createInteractiveRendererFactory(
  profileChoice: String,
  hudEnabled: AtomicBoolean? = null,
  statusLabel: (() -> String)? = null,
): TerminalRendererFactory = TerminalRendererFactory { caps, mode ->
  val useKitty =
    when (profileChoice.lowercase()) {
      "kitty" -> true
      "standard" -> false
      else -> caps.supportsKittyProfile
    }
  val inlineMode = mode is TerminalSessionMode.Inline
  val baseRenderer =
    if (useKitty) {
      createKittyRenderer(caps, mode.originCol, inlineMode)
    } else {
      createStandardRenderer(caps, mode.originCol, inlineMode)
    }
  if (hudEnabled != null && statusLabel != null) {
    baseRenderer.copy(
      emitter =
        HudOverlayFrameEmitter(
          delegate = baseRenderer.emitter,
          profileId = baseRenderer.profile.id,
          hudEnabled = hudEnabled,
          statusLabel = statusLabel,
        ),
    )
  } else {
    baseRenderer
  }
}

private fun createKittyRenderer(
  caps: TerminalCapabilities,
  originCol: Int,
  inlineMode: Boolean,
): TerminalRenderer {
  val profile =
    KittyTerminalProfile(
      ansiLevel = caps.ansiLevel,
      variableTextSizing = caps.supportsVariableTextSizing,
      synchronizedOutput = caps.synchronizedOutput,
      themeEvents = caps.themeEvents,
      extendedKeyboard = caps.kittyKeyboard,
    )
  val emitter =
    KittyFrameEmitter(
      KittyFrameEmitterConfig(
        ansiLevel = profile.capabilities.ansiLevel,
        originCol = originCol,
        originRow = 0,
        inlineMode = inlineMode,
        extendedUnderlines = profile.capabilities.extendedUnderlines,
        synchronizedOutput = profile.capabilities.synchronizedOutput,
        variableTextSizing = profile.capabilities.variableTextSizing,
        allowFractionalTextSizing = profile.allowFractionalTextSizing,
        tmuxPassthrough = caps.tmuxPassthrough,
        useUnicodePlaceholders = caps.tmuxPassthrough,
      ),
    )
  return TerminalRenderer(profile, emitter)
}

private fun createStandardRenderer(
  caps: TerminalCapabilities,
  originCol: Int,
  inlineMode: Boolean,
): TerminalRenderer {
  val profile = StandardTerminalProfile(ansiLevel = caps.ansiLevel)
  val emitter =
    StandardFrameEmitter(
      ansiLevel = profile.capabilities.ansiLevel,
      originCol = originCol,
      originRow = 0,
      inlineMode = inlineMode,
      extendedUnderlines = profile.capabilities.extendedUnderlines,
    )
  return TerminalRenderer(profile, emitter)
}

internal fun handleInteractiveKey(
  event: TerminalInputEvent.Key,
  app: RcliTerminalApp,
  hudEnabled: AtomicBoolean? = null,
): Boolean {
  if (event.type != KeyEventType.PRESS) return false
  val code = event.code
  val isCtrlQ =
    event.modifiers.ctrl &&
      code is KeyCode.Char &&
      (code.codePoint == 'q'.code || code.codePoint == 'Q'.code)
  if (isCtrlQ || (code == KeyCode.Escape && !app.isTextInputActive)) {
    app.stop()
    return true
  }
  val isCtrlD =
    hudEnabled != null &&
      event.modifiers.ctrl &&
      code is KeyCode.Char &&
      (code.codePoint == 'd'.code || code.codePoint == 'D'.code)
  if (isCtrlD) {
    val next = !hudEnabled.get()
    hudEnabled.set(next)
    app.setVariableOverride(HUD_VARIABLE_NAME, if (next) 1 else 0)
    return true
  }
  return false
}

internal class HudOverlayFrameEmitter(
  private val delegate: TerminalFrameEmitter,
  private val profileId: String,
  private val hudEnabled: AtomicBoolean,
  private val statusLabel: () -> String,
) : TerminalFrameEmitter, AutoCloseable {
  private var lastEmittedFrame: TerminalFrame? = null

  override fun emitFull(frame: TerminalFrame): String {
    val overlaid = applyOverlay(frame)
    lastEmittedFrame = overlaid
    return delegate.emitFull(overlaid)
  }

  override fun emitDiff(previous: TerminalFrame?, current: TerminalFrame): String {
    val overlaid = applyOverlay(current)
    val effectivePrevious = if (previous == null) null else lastEmittedFrame
    lastEmittedFrame = overlaid
    return delegate.emitDiff(effectivePrevious, overlaid)
  }

  override fun close() {
    lastEmittedFrame = null
    (delegate as? AutoCloseable)?.close()
  }

  private fun applyOverlay(frame: TerminalFrame): TerminalFrame {
    if (!hudEnabled.get() || frame.grid.columns <= 0 || frame.grid.rows <= 0) return frame
    val cols = frame.grid.columns
    val rows = frame.grid.rows
    val grid = CellGrid(cols, rows)
    for (row in 0 until rows) {
      for (col in 0 until cols) {
        val cell = frame.grid[col, row]
        if (!cell.isContinuation) {
          grid[col, row] = cell
        }
      }
    }
    val barText = " HUD[$profileId ${cols}x$rows ${statusLabel()}] ^D:HUD Esc/^Q:Quit "
    val hudRow = rows - 1
    val attrs = CellAttrs(reverse = true)
    for (col in 0 until cols) {
      val ch = if (col < barText.length) barText[col].toString() else " "
      grid[col, hudRow] = Cell(grapheme = ch, attrs = attrs)
    }
    return TerminalFrame(
      grid = grid.snapshot(),
      graphicsLayers = frame.graphicsLayers,
      cursor = frame.cursor,
    )
  }
}
