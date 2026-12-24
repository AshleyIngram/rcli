package codes.ingram.rcli.core.player

import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.TextInputSession
import androidx.compose.remote.core.TextInputSupport
import androidx.compose.remote.core.focus.FocusManager
import androidx.compose.remote.core.operations.layout.managers.TextInputLayout
import codes.ingram.rcli.core.context.DecodedBitmap
import codes.ingram.rcli.core.context.TerminalRemoteContext
import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.KeyEventType
import codes.ingram.rcli.core.events.KeyModifiers
import codes.ingram.rcli.core.events.MouseButton
import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics

internal enum class OverrideChannel {
  STRING,
  FLOAT,
  INT,
  BOOLEAN,
  LONG,
  COLOR,
  DATA,
}

internal data class VariableOverride(val channel: OverrideChannel, val value: Any) {
  fun applyTo(name: String, context: TerminalRemoteContext) {
    when (channel) {
      OverrideChannel.STRING -> context.setNamedStringOverride(name, value as String)
      OverrideChannel.FLOAT -> context.setNamedFloatOverride(name, value as Float)
      OverrideChannel.INT -> context.setNamedIntegerOverride(name, value as Int)
      OverrideChannel.BOOLEAN -> context.setNamedBooleanOverride(name, value as Boolean)
      OverrideChannel.LONG -> context.setNamedLong(name, value as Long)
      OverrideChannel.COLOR ->
        context.setNamedColorOverride(name, (value as TerminalColor.Rgb).argb)
      OverrideChannel.DATA -> context.setNamedDataOverride(name, value as DecodedBitmap)
    }
  }

  fun clearFrom(name: String, context: TerminalRemoteContext) {
    when (channel) {
      OverrideChannel.STRING -> context.clearNamedStringOverride(name)
      OverrideChannel.FLOAT -> context.clearNamedFloatOverride(name)
      OverrideChannel.INT -> context.clearNamedIntegerOverride(name)
      OverrideChannel.BOOLEAN -> context.clearNamedBooleanOverride(name)
      OverrideChannel.LONG -> context.clearNamedLongOverride(name)
      OverrideChannel.COLOR -> context.clearNamedColorOverride(name)
      OverrideChannel.DATA -> context.clearNamedDataOverride(name)
    }
  }
}

internal fun parseVariableOverride(name: String, value: Any): VariableOverride {
  val channel =
    when (value) {
      is String -> OverrideChannel.STRING
      is Float -> OverrideChannel.FLOAT
      is Int -> OverrideChannel.INT
      is Boolean -> OverrideChannel.BOOLEAN
      is Long -> OverrideChannel.LONG
      is TerminalColor.Rgb -> OverrideChannel.COLOR
      is DecodedBitmap -> OverrideChannel.DATA
      else ->
        throw IllegalArgumentException(
          "Unsupported variable override value for '$name': ${value::class.qualifiedName}",
        )
    }
  return VariableOverride(channel, value)
}

internal enum class TextInputKeyOutcome {
  NOT_ACTIVE,
  CONSUMED,
  IGNORED_WHILE_ACTIVE,
  ENDED_AND_PASS_THROUGH,
}

internal class TextInputController : TextInputSupport {
  private var activeSession: TextInputSession? = null
  private var lastKnownText: String = ""
  private var caretIndex: Int = 0

  override fun startTextInput(session: TextInputSession) {
    val previous = activeSession
    if (previous != null && previous !== session && previous.isActive) {
      previous.end()
    }
    attachSession(session)
  }

  override fun updateTextInputBounds(session: TextInputSession) {
    if (activeSession == null && session.isActive) {
      attachSession(session)
    }
  }

  override fun stopTextInput(session: TextInputSession) {
    if (activeSession === session) {
      clearLocalState()
    }
  }

  fun endActiveSession() {
    val previous = activeSession
    clearLocalState()
    if (previous != null && previous.isActive) {
      previous.end()
    }
  }

  fun dispatchKey(event: TerminalInputEvent.Key): TextInputKeyOutcome {
    val session = activeSession ?: return TextInputKeyOutcome.NOT_ACTIVE
    if (!session.isActive) {
      clearLocalState()
      return TextInputKeyOutcome.NOT_ACTIVE
    }
    if (hasCommandModifier(event.modifiers)) {
      return TextInputKeyOutcome.IGNORED_WHILE_ACTIVE
    }
    val text = syncedText(session)
    return handleEditingKey(event.code, text, session)
  }

  private fun handleEditingKey(
    code: KeyCode,
    text: String,
    session: TextInputSession,
  ): TextInputKeyOutcome =
    when (code) {
      is KeyCode.Char -> {
        if (code.codePoint == '\n'.code || code.codePoint == '\r'.code) {
          handleEnter(session, text)
        } else {
          insertText(session, text, String(Character.toChars(code.codePoint)))
        }
        TextInputKeyOutcome.CONSUMED
      }
      KeyCode.Enter -> {
        handleEnter(session, text)
        TextInputKeyOutcome.CONSUMED
      }
      KeyCode.Backspace -> {
        deleteBackward(session, text)
        TextInputKeyOutcome.CONSUMED
      }
      KeyCode.Delete -> {
        deleteForward(session, text)
        TextInputKeyOutcome.CONSUMED
      }
      KeyCode.Left -> {
        moveCaretByCodePoints(text, -1)
        TextInputKeyOutcome.CONSUMED
      }
      KeyCode.Right -> {
        moveCaretByCodePoints(text, 1)
        TextInputKeyOutcome.CONSUMED
      }
      KeyCode.Home -> {
        caretIndex = 0
        TextInputKeyOutcome.CONSUMED
      }
      KeyCode.End -> {
        caretIndex = text.length
        TextInputKeyOutcome.CONSUMED
      }
      KeyCode.Escape -> {
        endActiveSession()
        TextInputKeyOutcome.CONSUMED
      }
      KeyCode.Tab -> {
        endActiveSession()
        TextInputKeyOutcome.ENDED_AND_PASS_THROUGH
      }
      KeyCode.Up,
      KeyCode.Down,
      KeyCode.PageUp,
      KeyCode.PageDown -> TextInputKeyOutcome.CONSUMED
    }

  private fun handleEnter(session: TextInputSession, text: String) {
    if (session.layout.hasInputFlag(TextInputLayout.FLAG_SINGLE_LINE)) {
      endActiveSession()
    } else {
      insertText(session, text, "\n")
    }
  }

  private fun insertText(session: TextInputSession, text: String, insertion: String) {
    val maxLength = session.layout.maxLength
    val updated = text.substring(0, caretIndex) + insertion + text.substring(caretIndex)
    if (maxLength > 0 && updated.codePointCount(0, updated.length) > maxLength) {
      return
    }
    caretIndex += insertion.length
    lastKnownText = updated
    session.setText(updated)
  }

  private fun deleteBackward(session: TextInputSession, text: String) {
    if (caretIndex > 0) {
      val cutIndex = text.offsetByCodePoints(caretIndex, -1)
      val updated = text.substring(0, cutIndex) + text.substring(caretIndex)
      caretIndex = cutIndex
      lastKnownText = updated
      session.setText(updated)
    }
  }

  private fun deleteForward(session: TextInputSession, text: String) {
    if (caretIndex < text.length) {
      val nextIndex = text.offsetByCodePoints(caretIndex, 1)
      val updated = text.substring(0, caretIndex) + text.substring(nextIndex)
      lastKnownText = updated
      session.setText(updated)
    }
  }

  private fun moveCaretByCodePoints(text: String, delta: Int) {
    if (delta < 0 && caretIndex > 0) {
      caretIndex = text.offsetByCodePoints(caretIndex, -1)
    } else if (delta > 0 && caretIndex < text.length) {
      caretIndex = text.offsetByCodePoints(caretIndex, 1)
    }
  }

  private fun attachSession(session: TextInputSession) {
    activeSession = session
    val text = session.text
    lastKnownText = text
    caretIndex = text.length
  }

  private fun syncedText(session: TextInputSession): String {
    val text = session.text
    if (text != lastKnownText) {
      lastKnownText = text
      caretIndex = text.length
    } else {
      caretIndex = caretIndex.coerceIn(0, text.length)
    }
    return text
  }

  private fun clearLocalState() {
    activeSession = null
    lastKnownText = ""
    caretIndex = 0
  }
}

internal class PointerGestureTracker {
  private var active: Boolean = false
  private var downButton: MouseButton = MouseButton.NONE
  private var downX: Float = 0f
  private var downY: Float = 0f
  private var lastX: Float = 0f
  private var lastY: Float = 0f
  private var exceededTouchSlop: Boolean = false

  fun reset() {
    active = false
    downButton = MouseButton.NONE
    downX = 0f
    downY = 0f
    lastX = 0f
    lastY = 0f
    exceededTouchSlop = false
  }

  fun dispatch(
    event: TerminalInputEvent.Pointer,
    document: CoreDocument,
    context: TerminalRemoteContext,
    metrics: TerminalMetrics,
  ): Boolean {
    val x = event.pixelX ?: metrics.cellCenterX(event.col)
    val y = event.pixelY ?: metrics.cellCenterY(event.row)
    if (!x.isFinite() || !y.isFinite()) return false
    return when (event.kind) {
      PointerKind.DOWN -> handleDown(event, x, y, document, context)
      PointerKind.MOVE -> handleMove(x, y, document, context)
      PointerKind.UP -> handleUp(event, x, y, document, context)
      PointerKind.CANCEL -> handleCancel(x, y, document, context)
      PointerKind.SCROLL -> handleScroll(event, x, y, document, context, metrics)
    }
  }

  private fun handleDown(
    event: TerminalInputEvent.Pointer,
    x: Float,
    y: Float,
    document: CoreDocument,
    context: TerminalRemoteContext,
  ): Boolean {
    if (active) {
      document.touchCancel(context, lastX, lastY, 0f, 0f)
    }
    active = true
    downButton = event.button
    downX = x
    downY = y
    lastX = x
    lastY = y
    exceededTouchSlop = false
    return document.touchDown(context, x, y)
  }

  private fun handleMove(
    x: Float,
    y: Float,
    document: CoreDocument,
    context: TerminalRemoteContext,
  ): Boolean {
    if (!active) return false
    if (isOutsideTouchSlop(x, y, context.touchSlop)) {
      exceededTouchSlop = true
    }
    lastX = x
    lastY = y
    return document.touchDrag(context, x, y)
  }

  private fun handleUp(
    event: TerminalInputEvent.Pointer,
    x: Float,
    y: Float,
    document: CoreDocument,
    context: TerminalRemoteContext,
  ): Boolean {
    if (!active) return false
    if (event.button != MouseButton.NONE && event.button != downButton) return false
    val dx = finiteDelta(x, lastX)
    val dy = finiteDelta(y, lastY)
    val isPrimaryTap =
      downButton == MouseButton.LEFT &&
        !exceededTouchSlop &&
        !isOutsideTouchSlop(x, y, context.touchSlop)
    reset()
    val touchHandled = document.touchUp(context, x, y, dx, dy)
    val clickHandled = if (isPrimaryTap) document.onClick(context, x, y) else false
    return touchHandled || clickHandled
  }

  private fun handleCancel(
    x: Float,
    y: Float,
    document: CoreDocument,
    context: TerminalRemoteContext,
  ): Boolean {
    if (!active) return false
    val dx = finiteDelta(x, lastX)
    val dy = finiteDelta(y, lastY)
    reset()
    return document.touchCancel(context, x, y, dx, dy)
  }

  private fun handleScroll(
    event: TerminalInputEvent.Pointer,
    x: Float,
    y: Float,
    document: CoreDocument,
    context: TerminalRemoteContext,
    metrics: TerminalMetrics,
  ): Boolean {
    if (event.scrollDeltaY == 0) return false
    val deltaY = -(event.scrollDeltaY.toDouble() * metrics.cellPixelHeight.toDouble()).toFloat()
    val endY = y + deltaY
    if (!deltaY.isFinite() || !endY.isFinite()) return false
    if (active) {
      document.touchCancel(context, lastX, lastY, 0f, 0f)
      reset()
    }
    if (!document.touchDown(context, x, y)) return false
    val dragHandled = document.touchDrag(context, x, endY)
    val upHandled = document.touchUp(context, x, endY, 0f, deltaY)
    return dragHandled || upHandled
  }

  private fun isOutsideTouchSlop(x: Float, y: Float, touchSlop: Float): Boolean {
    val slop = if (touchSlop.isFinite() && touchSlop >= 0f) touchSlop.toDouble() else 0.0
    val dx = x.toDouble() - downX.toDouble()
    val dy = y.toDouble() - downY.toDouble()
    return dx * dx + dy * dy > slop * slop
  }

  private fun finiteDelta(current: Float, previous: Float): Float =
    (current.toDouble() - previous.toDouble())
      .coerceIn(-Float.MAX_VALUE.toDouble(), Float.MAX_VALUE.toDouble())
      .toFloat()
}

internal object PlayerKeyRouter {
  private const val SPACE_CODE_POINT: Int = ' '.code

  fun dispatchKey(
    event: TerminalInputEvent.Key,
    document: CoreDocument,
    context: TerminalRemoteContext,
    textInput: TextInputController,
  ): Boolean {
    if (event.type == KeyEventType.RELEASE) return false
    return when (textInput.dispatchKey(event)) {
      TextInputKeyOutcome.CONSUMED -> true
      TextInputKeyOutcome.IGNORED_WHILE_ACTIVE -> false
      TextInputKeyOutcome.ENDED_AND_PASS_THROUGH -> {
        dispatchToFocus(event, document, context)
        true
      }
      TextInputKeyOutcome.NOT_ACTIVE -> dispatchToFocus(event, document, context)
    }
  }

  private fun dispatchToFocus(
    event: TerminalInputEvent.Key,
    document: CoreDocument,
    context: TerminalRemoteContext,
  ): Boolean {
    if (hasCommandModifier(event.modifiers)) return false
    val focusManager = document.focusManager
    val direction = focusDirectionFor(event)
    if (direction != null) {
      return focusManager.moveFocus(context, direction)
    }
    return when {
      event.code == KeyCode.Escape ->
        focusManager.hasFocusedComponent(context) && focusManager.clearFocus(context)
      isFocusActivationKey(event) -> activateFocusedComponent(focusManager, document, context)
      else -> false
    }
  }

  private fun focusDirectionFor(event: TerminalInputEvent.Key): Int? {
    if (hasCommandModifier(event.modifiers)) return null
    return when (event.code) {
      KeyCode.Tab ->
        if (event.modifiers.shift) FocusManager.FOCUS_PREVIOUS else FocusManager.FOCUS_NEXT
      KeyCode.Left -> FocusManager.FOCUS_LEFT
      KeyCode.Right -> FocusManager.FOCUS_RIGHT
      KeyCode.Up -> FocusManager.FOCUS_UP
      KeyCode.Down -> FocusManager.FOCUS_DOWN
      else -> null
    }
  }

  private fun isFocusActivationKey(event: TerminalInputEvent.Key): Boolean {
    if (hasCommandModifier(event.modifiers)) return false
    return when (val code = event.code) {
      KeyCode.Enter -> true
      is KeyCode.Char -> code.codePoint == SPACE_CODE_POINT
      else -> false
    }
  }

  private fun activateFocusedComponent(
    focusManager: FocusManager,
    document: CoreDocument,
    context: TerminalRemoteContext,
  ): Boolean {
    if (!focusManager.hasFocusedComponent(context)) return false
    val bounds = FloatArray(4)
    if (!focusManager.getFocusedBounds(context, bounds)) return false
    val centerX = (bounds[0] + bounds[2]) * 0.5f
    val centerY = (bounds[1] + bounds[3]) * 0.5f
    if (!centerX.isFinite() || !centerY.isFinite()) return false
    return document.onClick(context, centerX, centerY)
  }
}

private fun hasCommandModifier(modifiers: KeyModifiers): Boolean =
  modifiers.ctrl || modifiers.alt || modifiers.meta
