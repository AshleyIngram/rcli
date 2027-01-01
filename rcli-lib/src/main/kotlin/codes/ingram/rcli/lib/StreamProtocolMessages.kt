package codes.ingram.rcli.lib

import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.KeyEventType
import codes.ingram.rcli.core.events.KeyModifiers
import codes.ingram.rcli.core.events.MouseButton
import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.profile.ProfileCapabilities
import codes.ingram.rcli.core.profile.ProfileCompatibilityReport
import codes.ingram.rcli.core.profile.SupportLevel
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.TerminalColor
import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal val STREAM_PROTOCOL_JSON: Json = Json {
  ignoreUnknownKeys = true
  classDiscriminator = "type"
  encodeDefaults = true
  explicitNulls = false
}

/** Terminal capabilities advertised in a [StreamOutboundMessage.Ready] handshake. */
@Serializable
public data class StreamCapabilities(
  public val ansiLevel: String,
  public val synchronizedOutput: Boolean,
  public val themeEvents: Boolean,
  public val inlineGraphics: Boolean,
  public val extendedKeyboard: Boolean,
  public val variableTextSizing: Boolean,
  public val extendedUnderlines: Boolean,
)

/** Inbound NDJSON control messages sent by an external host CLI to `StreamProtocol`. */
@Serializable
public sealed interface StreamInboundMessage {
  /** Loads a base64-encoded RemoteCompose `.rc` document into the session view. */
  @Serializable
  @SerialName("load_document")
  public data class LoadDocument(public val dataBase64: String) : StreamInboundMessage

  /**
   * Sets or clears a named variable override (`string`, `float`, `int`, `boolean`, or unsigned
   * 32-bit ARGB `color` in `0..0xFFFFFFFF`). Exactly one value field must be set unless [clear] is
   * `true`, in which case no value fields or [valueType] may be set.
   */
  @Serializable
  @SerialName("set_variable")
  public data class SetVariable(
    public val name: String,
    public val valueType: String? = null,
    public val stringValue: String? = null,
    public val floatValue: Float? = null,
    public val intValue: Int? = null,
    public val booleanValue: Boolean? = null,
    public val colorValue: Long? = null,
    public val clear: Boolean = false,
  ) : StreamInboundMessage

  /** Updates the active theme polarity (`"light"`, `"dark"`, or `"unspecified"`). */
  @Serializable
  @SerialName("set_theme")
  public data class SetTheme(public val theme: String) : StreamInboundMessage

  /**
   * Resizes and optionally repositions the active viewport.
   *
   * Omitted (`null`) fields ([originCol], [originRow], [inlineMode], [cellPixelWidth],
   * [cellPixelHeight], and [density]) preserve the active viewport's current values.
   */
  @Serializable
  @SerialName("resize")
  public data class Resize(
    public val columns: Int,
    public val rows: Int,
    public val originCol: Int? = null,
    public val originRow: Int? = null,
    public val inlineMode: Boolean? = null,
    public val cellPixelWidth: Float? = null,
    public val cellPixelHeight: Float? = null,
    public val density: Float? = null,
  ) : StreamInboundMessage

  /**
   * Dispatches a keyboard event into the active document (`key` is a named key or `"char"` with a
   * single Unicode scalar in [char]; [modifiers] accepts `shift`, `alt`, `ctrl`/`control`,
   * `meta`/`super`/`cmd`).
   */
  @Serializable
  @SerialName("key_event")
  public data class KeyEvent(
    public val key: String,
    public val char: String? = null,
    public val modifiers: List<String> = emptyList(),
    public val repeat: Boolean = false,
  ) : StreamInboundMessage

  /**
   * Dispatches a mouse/pointer event into the active document.
   *
   * Coordinates are host-global (relative to the terminal's top-left, not the viewport): [col] and
   * [row] are 0-based cells, and [pixelX]/[pixelY] (provided together when present) are finite host
   * pixels. They are translated against the active viewport origin before document dispatch.
   */
  @Serializable
  @SerialName("mouse_event")
  public data class MouseEvent(
    public val kind: String,
    public val col: Int,
    public val row: Int,
    public val button: String = "left",
    public val modifiers: List<String> = emptyList(),
    public val pixelX: Float? = null,
    public val pixelY: Float? = null,
    public val scrollDeltaY: Int = 0,
  ) : StreamInboundMessage

  /**
   * Renders and emits the loaded document's current [StreamOutboundMessage.Frame].
   *
   * The server never emits a frame unprompted, so a host animates a document by sending this once
   * the last frame's [StreamOutboundMessage.Frame.nextWakeDelayMs] has passed. That leaves pacing
   * to the host, which can slow down or stop while nobody is looking.
   */
  @Serializable @SerialName("request_frame") public data object RequestFrame : StreamInboundMessage

  /** Gracefully terminates the streaming session. */
  @Serializable @SerialName("shutdown") public data object Shutdown : StreamInboundMessage
}

/** Outbound NDJSON event messages emitted by `StreamProtocol` to the host CLI. */
@Serializable
public sealed interface StreamOutboundMessage {
  /** Initial session handshake advertising the active profile, viewport size, and capabilities. */
  @Serializable
  @SerialName("ready")
  public data class Ready(
    public val profileId: String,
    public val columns: Int,
    public val rows: Int,
    public val capabilities: StreamCapabilities,
  ) : StreamOutboundMessage

  /** Compatibility report produced whenever a document is loaded. */
  @Serializable
  @SerialName("compatibility_report")
  public data class CompatibilityReport(
    public val profileId: String,
    public val apiLevel: Int,
    public val isFullySupported: Boolean,
    public val supportedCount: Int,
    public val approximatedCount: Int,
    public val unsupportedCount: Int,
    public val unsupportedOpcodes: List<Int>,
    public val approximatedOpcodes: List<Int>,
  ) : StreamOutboundMessage

  /**
   * Host action emitted by the loaded RemoteCompose document. ID actions set [actionId] and
   * [metadata]; named actions set [name] and optional stringified [value] / [valueType].
   */
  @Serializable
  @SerialName("host_action")
  public data class HostAction(
    public val actionId: Int? = null,
    public val name: String? = null,
    public val metadata: String? = null,
    public val value: String? = null,
    public val valueType: String? = null,
  ) : StreamOutboundMessage

  /** Notification emitted whenever [focusedComponentId] changes (`null` when unfocused). */
  @Serializable
  @SerialName("focus_changed")
  public data class FocusChanged(public val focusedComponentId: Int? = null) : StreamOutboundMessage

  /** Rendered terminal wire frame and repaint scheduling metadata. */
  @Serializable
  @SerialName("frame")
  public data class Frame(
    public val wire: String,
    public val columns: Int,
    public val rows: Int,
    public val needsRepaint: Boolean,
    public val nextWakeDelayMs: Long? = null,
  ) : StreamOutboundMessage

  /**
   * Structured protocol or validation error reported to the host CLI.
   *
   * Non-fatal recoverable errors (such as invalid JSON or field validation failures) leave the
   * stream open for subsequent messages, whereas fatal framing errors (such as malformed or
   * oversized binary frames) terminate the stream after emitting this message.
   */
  @Serializable
  @SerialName("error")
  public data class Error(public val code: String, public val message: String) :
    StreamOutboundMessage
}

internal fun ProfileCapabilities.toStreamCapabilities(): StreamCapabilities =
  StreamCapabilities(
    ansiLevel = ansiLevel.name.lowercase(Locale.ROOT),
    synchronizedOutput = synchronizedOutput,
    themeEvents = themeEvents,
    inlineGraphics = inlineGraphics,
    extendedKeyboard = extendedKeyboard,
    variableTextSizing = variableTextSizing,
    extendedUnderlines = extendedUnderlines,
  )

internal fun ProfileCompatibilityReport.toOutboundMessage():
  StreamOutboundMessage.CompatibilityReport =
  StreamOutboundMessage.CompatibilityReport(
    profileId = profileId,
    apiLevel = apiLevel,
    isFullySupported = isFullySupported,
    supportedCount = supportedOpcodeCount,
    approximatedCount = approximatedOpcodeCount,
    unsupportedCount = unsupportedOpcodeCount,
    unsupportedOpcodes =
      diagnostics.filter { it.supportLevel == SupportLevel.UNSUPPORTED }.map { it.opcode },
    approximatedOpcodes =
      diagnostics.filter { it.supportLevel == SupportLevel.APPROXIMATED }.map { it.opcode },
  )

internal fun HostActionEvent.toOutboundMessage(): StreamOutboundMessage.HostAction =
  when (this) {
    is HostActionEvent.IdAction ->
      StreamOutboundMessage.HostAction(actionId = id, metadata = metadata)
    is HostActionEvent.NamedAction -> {
      val (encodedValue, valueType) = encodeActionValue(value)
      StreamOutboundMessage.HostAction(
        name = name,
        value = encodedValue,
        valueType = valueType,
      )
    }
  }

private fun encodeActionValue(value: Any?): Pair<String?, String?> =
  when (value) {
    null -> null to null
    is String -> value to "string"
    is Int -> value.toString() to "int"
    is Float -> value.toString() to "float"
    is Boolean -> value.toString() to "boolean"
    is Long -> value.toString() to "long"
    else -> value.toString() to (value::class.simpleName?.lowercase(Locale.ROOT) ?: "object")
  }

internal fun parseStreamTheme(raw: String): TerminalTheme =
  when (raw.trim().lowercase(Locale.ROOT)) {
    "light" -> TerminalTheme.LIGHT
    "dark" -> TerminalTheme.DARK
    "unspecified",
    "unknown" -> TerminalTheme.UNKNOWN
    else ->
      throw IllegalArgumentException(
        "Unsupported theme '$raw'; expected 'light', 'dark', or 'unspecified'",
      )
  }

internal fun resolveVariableValue(message: StreamInboundMessage.SetVariable): Any? {
  require(message.name.isNotBlank()) { "Variable name must not be blank" }
  val candidates =
    buildList<Pair<String, Any>> {
      message.stringValue?.let { add("string" to it) }
      message.floatValue?.let { add("float" to it) }
      message.intValue?.let { add("int" to it) }
      message.booleanValue?.let { add("boolean" to it) }
      message.colorValue?.let { add("color" to it) }
    }
  if (message.clear) {
    require(candidates.isEmpty() && message.valueType == null) {
      "clear=true must not be combined with value fields or valueType"
    }
    return null
  }
  require(candidates.size == 1) {
    "Exactly one value field must be provided when clear=false, found ${candidates.size}"
  }
  val (inferredType, resolvedValue) = candidates.single()
  val declaredType = message.valueType?.trim()?.lowercase(Locale.ROOT)
  require(declaredType == null || declaredType == inferredType) {
    "valueType '$declaredType' does not match provided '$inferredType' value"
  }
  if (resolvedValue is Float) {
    require(resolvedValue.isFinite()) { "floatValue must be finite, was $resolvedValue" }
  }
  if (resolvedValue is Long) {
    require(resolvedValue in 0L..MAX_UNSIGNED_ARGB) {
      "colorValue must be an unsigned 32-bit ARGB value in 0..$MAX_UNSIGNED_ARGB, " +
        "was $resolvedValue"
    }
    return TerminalColor.Rgb(resolvedValue.toInt())
  }
  return resolvedValue
}

private const val MAX_UNSIGNED_ARGB: Long = 0xFFFFFFFFL

internal fun parseStreamKeyEvent(message: StreamInboundMessage.KeyEvent): TerminalInputEvent.Key {
  val normalizedKey = message.key.trim().lowercase(Locale.ROOT)
  val code = parseKeyCode(normalizedKey, message.char)
  val modifiers = parseKeyModifiers(message.modifiers)
  val eventType = if (message.repeat) KeyEventType.REPEAT else KeyEventType.PRESS
  return TerminalInputEvent.Key(code = code, modifiers = modifiers, type = eventType)
}

private val NAMED_KEY_CODES: Map<String, KeyCode> =
  mapOf(
    "enter" to KeyCode.Enter,
    "return" to KeyCode.Enter,
    "tab" to KeyCode.Tab,
    "escape" to KeyCode.Escape,
    "esc" to KeyCode.Escape,
    "backspace" to KeyCode.Backspace,
    "delete" to KeyCode.Delete,
    "del" to KeyCode.Delete,
    "up" to KeyCode.Up,
    "down" to KeyCode.Down,
    "left" to KeyCode.Left,
    "right" to KeyCode.Right,
    "home" to KeyCode.Home,
    "end" to KeyCode.End,
    "page_up" to KeyCode.PageUp,
    "pageup" to KeyCode.PageUp,
    "page_down" to KeyCode.PageDown,
    "pagedown" to KeyCode.PageDown,
    "space" to KeyCode.Char(' '.code),
  )

private fun parseKeyCode(normalizedKey: String, charText: String?): KeyCode {
  if (normalizedKey == "char") {
    require(charText != null && charText.isNotEmpty()) {
      "key='char' requires a non-empty 'char' scalar string"
    }
    require(charText.codePointCount(0, charText.length) == 1) {
      "key='char' requires exactly one Unicode scalar code point, got ${charText.length} units"
    }
    return KeyCode.Char(charText.codePointAt(0))
  }
  require(charText == null) { "Field 'char' is only valid when key='char'" }
  return NAMED_KEY_CODES[normalizedKey]
    ?: throw IllegalArgumentException("Unsupported key '$normalizedKey'")
}

internal fun parseStreamMouseEvent(
  message: StreamInboundMessage.MouseEvent,
): TerminalInputEvent.Pointer {
  val kind =
    when (message.kind.trim().lowercase(Locale.ROOT)) {
      "down",
      "press" -> PointerKind.DOWN
      "move",
      "drag" -> PointerKind.MOVE
      "up",
      "release" -> PointerKind.UP
      "scroll",
      "wheel" -> PointerKind.SCROLL
      "cancel" -> PointerKind.CANCEL
      else -> throw IllegalArgumentException("Unsupported mouse event kind '${message.kind}'")
    }
  val button =
    when (message.button.trim().lowercase(Locale.ROOT)) {
      "left" -> MouseButton.LEFT
      "middle" -> MouseButton.MIDDLE
      "right" -> MouseButton.RIGHT
      "none" -> MouseButton.NONE
      else -> throw IllegalArgumentException("Unsupported mouse button '${message.button}'")
    }
  return TerminalInputEvent.Pointer(
    kind = kind,
    col = message.col,
    row = message.row,
    button = button,
    modifiers = parseKeyModifiers(message.modifiers),
    scrollDeltaY = message.scrollDeltaY,
    pixelX = message.pixelX,
    pixelY = message.pixelY,
  )
}

private fun parseKeyModifiers(rawModifiers: List<String>): KeyModifiers {
  var shift = false
  var alt = false
  var ctrl = false
  var meta = false
  for (raw in rawModifiers) {
    when (raw.trim().lowercase(Locale.ROOT)) {
      "shift" -> shift = true
      "alt" -> alt = true
      "ctrl",
      "control" -> ctrl = true
      "meta",
      "super",
      "cmd" -> meta = true
      else -> throw IllegalArgumentException("Unsupported key modifier '$raw'")
    }
  }
  return KeyModifiers(shift = shift, alt = alt, ctrl = ctrl, meta = meta)
}
