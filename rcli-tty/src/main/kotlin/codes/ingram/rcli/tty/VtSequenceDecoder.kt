package codes.ingram.rcli.tty

import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.KeyEventType
import codes.ingram.rcli.core.events.KeyModifiers
import codes.ingram.rcli.core.events.MouseButton
import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.profile.TerminalTheme

private const val MAX_RESIZE_DIM = 65_535
private const val KITTY_PUA_START = 57_358
private const val KITTY_PUA_END = 57_454
private const val KITTY_KP_INSERT = 57_425
private const val ABSENT_INT = -1
private const val INVALID_INT = -2

private val DEFAULT_MOD_EVENT = ModEvent(KeyModifiers.NONE, KeyEventType.PRESS, false)

private val CSI_CURSOR_KEYS: Map<Char, KeyCode> =
  mapOf(
    'A' to KeyCode.Up,
    'B' to KeyCode.Down,
    'C' to KeyCode.Right,
    'D' to KeyCode.Left,
    'H' to KeyCode.Home,
    'F' to KeyCode.End,
  )

private val SS3_KEYS: Map<Char, KeyCode> = buildMap {
  putAll(CSI_CURSOR_KEYS)
  put('M', KeyCode.Enter)
  put('X', KeyCode.Char('='.code))
  "*+,-./0123456789".forEachIndexed { i, ch -> put('j' + i, KeyCode.Char(ch.code)) }
}

private val F1_TO_F4: Map<Char, SpecialKey> =
  mapOf('P' to SpecialKey.F1, 'Q' to SpecialKey.F2, 'R' to SpecialKey.F3, 'S' to SpecialKey.F4)

private val TILDE_KEYS: Map<Int, KeyCode> =
  mapOf(
    1 to KeyCode.Home,
    3 to KeyCode.Delete,
    4 to KeyCode.End,
    5 to KeyCode.PageUp,
    6 to KeyCode.PageDown,
    7 to KeyCode.Home,
    8 to KeyCode.End,
  )

private val TILDE_SPECIAL_KEYS: Map<Int, SpecialKey> = buildMap {
  put(2, SpecialKey.INSERT)
  val f1ToF5 = listOf(SpecialKey.F1, SpecialKey.F2, SpecialKey.F3, SpecialKey.F4, SpecialKey.F5)
  val f6ToF10 = listOf(SpecialKey.F6, SpecialKey.F7, SpecialKey.F8, SpecialKey.F9, SpecialKey.F10)
  f1ToF5.forEachIndexed { i, key -> put(11 + i, key) }
  f6ToF10.forEachIndexed { i, key -> put(17 + i, key) }
  put(23, SpecialKey.F11)
  put(24, SpecialKey.F12)
}

private val KITTY_ASCII_KEYS: Map<Int, KeyCode> =
  mapOf(9 to KeyCode.Tab, 13 to KeyCode.Enter, 27 to KeyCode.Escape, 127 to KeyCode.Backspace)

private val KITTY_PUA_KEYS: Map<Int, KeyCode> = buildMap {
  for (d in 0..9) put(57_399 + d, KeyCode.Char('0'.code + d))
  "./*-+".forEachIndexed { i, ch -> put(57_409 + i, KeyCode.Char(ch.code)) }
  put(57_414, KeyCode.Enter)
  put(57_415, KeyCode.Char('='.code))
  put(57_416, KeyCode.Char(','.code))
  put(57_417, KeyCode.Left)
  put(57_418, KeyCode.Right)
  put(57_419, KeyCode.Up)
  put(57_420, KeyCode.Down)
  put(57_421, KeyCode.PageUp)
  put(57_422, KeyCode.PageDown)
  put(57_423, KeyCode.Home)
  put(57_424, KeyCode.End)
  put(57_426, KeyCode.Delete)
}

private data class ModEvent(
  val modifiers: KeyModifiers,
  val type: KeyEventType,
  val hasExplicitType: Boolean,
)

/**
 * Pure stateless decoder for framed VT/ANSI CSI and SS3 sequences, including xterm modifiers, tilde
 * keys, Kitty CSI-u keyboard events, SGR 1006 mouse reports, Mode 2031 theme notifications, Mode
 * 2048 in-band resize reports, and focus tracking.
 */
internal object VtSequenceDecoder {
  fun decodeCsi(
    prefix: Char,
    params: String,
    intermediates: String,
    finalByte: Char,
    out: MutableList<TerminalEvent>,
    sgrPixelsMouse: Boolean = false,
  ) {
    if (intermediates.isNotEmpty()) return
    when (prefix) {
      '<' ->
        if (finalByte == 'M' || finalByte == 'm') {
          decodeSgrMouse(params, finalByte == 'M', sgrPixelsMouse, out)
        }
      '?' -> if (finalByte == 'n') decodeThemeReport(params, out)
      '\u0000' -> decodePlainCsi(params, finalByte, out)
    }
  }

  fun decodeSs3(finalByte: Char, modDigit: Int, out: MutableList<TerminalEvent>) {
    val mods =
      when (modDigit) {
        0 -> KeyModifiers.NONE
        in 2..9 -> decodeModifiers(modDigit - 1)
        else -> return
      }
    val key = SS3_KEYS[finalByte]
    if (key != null) {
      emitKey(key, mods, KeyEventType.PRESS, out)
    } else {
      F1_TO_F4[finalByte]?.let { out.add(TerminalEvent.SpecialKeyEvent(it, mods)) }
    }
  }

  private fun decodePlainCsi(params: String, finalByte: Char, out: MutableList<TerminalEvent>) {
    when (finalByte) {
      'I' -> if (params.isEmpty()) out.add(TerminalEvent.FocusChanged(true))
      'O' -> if (params.isEmpty()) out.add(TerminalEvent.FocusChanged(false))
      't' -> decodeInBandResize(params, out)
      '~' -> decodeTildeKey(params, out)
      'u' -> decodeKittyKey(params, out)
      else -> decodeFinalKey(params, finalByte, out)
    }
  }

  private fun decodeFinalKey(params: String, finalByte: Char, out: MutableList<TerminalEvent>) {
    val isBackTab = finalByte == 'Z'
    val cursorKey = CSI_CURSOR_KEYS[finalByte]
    val specialKey = F1_TO_F4[finalByte]
    if (!isBackTab && cursorKey == null && specialKey == null) return

    val modEvent = parseFinalKeyMod(params, isF3 = finalByte == 'R') ?: return
    when {
      isBackTab -> emitKey(KeyCode.Tab, modEvent.modifiers.copy(shift = true), modEvent.type, out)
      cursorKey != null -> emitKey(cursorKey, modEvent.modifiers, modEvent.type, out)
      specialKey != null ->
        out.add(TerminalEvent.SpecialKeyEvent(specialKey, modEvent.modifiers, modEvent.type))
    }
  }

  private fun decodeTildeKey(params: String, out: MutableList<TerminalEvent>) {
    if (params.isEmpty()) return
    val parts = params.split(';')
    if (parts.size == 3 && parts[0] == "27") {
      val modEvent = decodeModEvent(parts[1])
      val cp = parseUnsignedInt(parts[2])
      if (modEvent != null && cp != null) emitKittyCodepoint(cp, null, IntArray(0), modEvent, out)
      return
    }
    val num = if (parts.size in 1..2) parseUnsignedInt(parts[0]) else null
    val modEvent = if (parts.size == 2) decodeModEvent(parts[1]) else DEFAULT_MOD_EVENT
    if (num == null || modEvent == null) return
    val key = TILDE_KEYS[num]
    if (key != null) {
      emitKey(key, modEvent.modifiers, modEvent.type, out)
    } else {
      TILDE_SPECIAL_KEYS[num]?.let {
        out.add(TerminalEvent.SpecialKeyEvent(it, modEvent.modifiers, modEvent.type))
      }
    }
  }

  private fun decodeKittyKey(params: String, out: MutableList<TerminalEvent>) {
    if (params.isEmpty()) return
    val parts = params.split(';')
    val keySubs = if (parts.size in 1..3) parts[0].split(':') else return
    if (keySubs.size !in 1..3) return
    val keyCp = parseUnsignedInt(keySubs[0])
    val shiftedCp = parseOptionalUnsignedInt(keySubs.getOrNull(1))
    val baseCp = parseOptionalUnsignedInt(keySubs.getOrNull(2))
    val modEvent = if (parts.size >= 2) decodeModEvent(parts[1]) else DEFAULT_MOD_EVENT
    val textCps =
      if (parts.size == 3 && parts[2].isNotEmpty()) parseUnsignedInts(parts[2], ':')
      else IntArray(0)
    if (keyCp != null && shiftedCp != INVALID_INT && baseCp != INVALID_INT) {
      if (modEvent != null && textCps != null) {
        emitKittyCodepoint(keyCp, shiftedCp.takeIf { it >= 0 }, textCps, modEvent, out)
      }
    }
  }

  private fun decodeSgrMouse(
    params: String,
    pressed: Boolean,
    sgrPixelsMouse: Boolean,
    out: MutableList<TerminalEvent>,
  ) {
    val nums = if (sgrPixelsMouse) parseSgrPixelNums(params) else parseUnsignedInts(params)
    if (nums == null || nums.size != 3 || (nums[0] and 0x7F.inv()) != 0) return

    val cb = nums[0]
    val col = if (sgrPixelsMouse) 0 else (nums[1] - 1).coerceAtLeast(0)
    val row = if (sgrPixelsMouse) 0 else (nums[2] - 1).coerceAtLeast(0)
    val pixelX = if (sgrPixelsMouse) nums[1].toFloat() else null
    val pixelY = if (sgrPixelsMouse) nums[2].toFloat() else null
    val pointer = buildSgrPointer(pressed, cb, col, row, pixelX, pixelY)
    if (pointer != null) out.add(TerminalEvent.Input(pointer))
  }

  private fun buildSgrPointer(
    pressed: Boolean,
    cb: Int,
    col: Int,
    row: Int,
    pixelX: Float?,
    pixelY: Float?,
  ): TerminalInputEvent.Pointer? {
    val mods = KeyModifiers(shift = (cb and 4) != 0, alt = (cb and 8) != 0, ctrl = (cb and 16) != 0)
    val code = cb and 3
    return when {
      (cb and 64) != 0 -> buildSgrWheel(pressed, cb, col, row, mods, pixelX, pixelY)
      (cb and 32) != 0 ->
        if (pressed) {
          TerminalInputEvent.Pointer(
            PointerKind.MOVE,
            col,
            row,
            mouseButton(code),
            mods,
            pixelX = pixelX,
            pixelY = pixelY,
          )
        } else {
          null
        }
      else -> {
        val button = mouseButton(code)
        val kind = if (pressed && button != MouseButton.NONE) PointerKind.DOWN else PointerKind.UP
        TerminalInputEvent.Pointer(kind, col, row, button, mods, pixelX = pixelX, pixelY = pixelY)
      }
    }
  }

  private fun decodeThemeReport(params: String, out: MutableList<TerminalEvent>) {
    val nums = parseUnsignedInts(params) ?: return
    if (nums.size != 2 || nums[0] != 997) return
    when (nums[1]) {
      1 -> out.add(TerminalEvent.ThemeChanged(TerminalTheme.DARK))
      2 -> out.add(TerminalEvent.ThemeChanged(TerminalTheme.LIGHT))
    }
  }

  private fun decodeInBandResize(params: String, out: MutableList<TerminalEvent>) {
    val nums = parseUnsignedInts(params) ?: return
    val validShape = (nums.size == 3 || nums.size == 5) && nums[0] == 48
    if (!validShape || nums[1] !in 1..MAX_RESIZE_DIM || nums[2] !in 1..MAX_RESIZE_DIM) return
    buildResizeEvent(TerminalSize(columns = nums[2], rows = nums[1]), nums)?.let(out::add)
  }
}

private fun parseFinalKeyMod(params: String, isF3: Boolean): ModEvent? {
  if (params.isEmpty()) return DEFAULT_MOD_EVENT
  val parts = params.split(';')
  val rawMod = if (parts.size == 2 && parts[0] == "1") parts[1] else null
  val modEvent =
    when {
      parts.size == 1 && parts[0] == "1" && !isF3 -> DEFAULT_MOD_EVENT
      rawMod != null -> decodeModEvent(rawMod)
      else -> null
    }
  val bareMod =
    modEvent != null && modEvent.modifiers == KeyModifiers.NONE && !modEvent.hasExplicitType
  return if (isF3 && bareMod) null else modEvent
}

private fun emitKittyCodepoint(
  keyCp: Int,
  shiftedCp: Int?,
  textCps: IntArray,
  modEvent: ModEvent,
  out: MutableList<TerminalEvent>,
) {
  val asciiKey = KITTY_ASCII_KEYS[keyCp]
  when {
    asciiKey != null -> emitKey(asciiKey, modEvent.modifiers, modEvent.type, out)
    keyCp == KITTY_KP_INSERT ->
      out.add(TerminalEvent.SpecialKeyEvent(SpecialKey.INSERT, modEvent.modifiers, modEvent.type))
    keyCp in KITTY_PUA_START..KITTY_PUA_END ->
      KITTY_PUA_KEYS[keyCp]?.let { emitKey(it, modEvent.modifiers, modEvent.type, out) }
    else -> emitKittyCharKey(keyCp, shiftedCp, textCps, modEvent, out)
  }
}

private fun emitKittyCharKey(
  keyCp: Int,
  shiftedCp: Int?,
  textCps: IntArray,
  modEvent: ModEvent,
  out: MutableList<TerminalEvent>,
) {
  val hasCmd = modEvent.modifiers.ctrl || modEvent.modifiers.alt || modEvent.modifiers.meta
  val shifted = if (!hasCmd && modEvent.modifiers.shift) shiftedCp else null
  if (!hasCmd && textCps.isNotEmpty()) {
    for (cp in textCps) {
      if (isPrintableScalar(cp)) emitKey(KeyCode.Char(cp), modEvent.modifiers, modEvent.type, out)
    }
  } else if (shifted != null && isPrintableScalar(shifted)) {
    emitKey(KeyCode.Char(shifted), modEvent.modifiers, modEvent.type, out)
  } else if (isPrintableScalar(keyCp)) {
    emitKey(KeyCode.Char(keyCp), modEvent.modifiers, modEvent.type, out)
  }
}

private fun buildSgrWheel(
  pressed: Boolean,
  cb: Int,
  col: Int,
  row: Int,
  mods: KeyModifiers,
  pixelX: Float? = null,
  pixelY: Float? = null,
): TerminalInputEvent.Pointer? {
  if (!pressed || (cb and 32) != 0) return null
  val deltaY = if ((cb and 3) == 0) -1 else if ((cb and 3) == 1) 1 else return null
  return TerminalInputEvent.Pointer(
    PointerKind.SCROLL,
    col,
    row,
    MouseButton.NONE,
    mods,
    deltaY,
    pixelX = pixelX,
    pixelY = pixelY,
  )
}

private fun buildResizeEvent(size: TerminalSize, nums: IntArray): TerminalEvent.Resize? {
  if (nums.size == 3) return TerminalEvent.Resize(size)
  val heightPx = nums[3]
  val widthPx = nums[4]
  return when {
    heightPx !in 0..MAX_RESIZE_DIM || widthPx !in 0..MAX_RESIZE_DIM -> null
    heightPx > 0 && widthPx > 0 ->
      TerminalEvent.Resize(size, pixelWidth = widthPx, pixelHeight = heightPx)
    heightPx == 0 && widthPx == 0 -> TerminalEvent.Resize(size)
    else -> null
  }
}

private fun decodeModEvent(raw: String): ModEvent? {
  val colon = raw.indexOf(':')
  if (colon != -1 && raw.indexOf(':', colon + 1) != -1) return null
  val modPart = if (colon == -1) raw else raw.substring(0, colon)
  val typePart = if (colon == -1) null else raw.substring(colon + 1)
  val mod = if (modPart.isEmpty()) 1 else parseUnsignedInt(modPart)
  val type = parseEventType(typePart)
  return if (mod != null && mod >= 1 && type != null) {
    ModEvent(decodeModifiers(mod - 1), type, hasExplicitType = !typePart.isNullOrEmpty())
  } else {
    null
  }
}

private fun parseEventType(raw: String?): KeyEventType? =
  when (raw) {
    null,
    "",
    "1" -> KeyEventType.PRESS
    "2" -> KeyEventType.REPEAT
    "3" -> KeyEventType.RELEASE
    else -> null
  }

private fun decodeModifiers(bits: Int): KeyModifiers =
  KeyModifiers((bits and 1) != 0, (bits and 2) != 0, (bits and 4) != 0, (bits and 56) != 0)

private fun parseUnsignedInts(raw: String, sep: Char = ';'): IntArray? {
  if (raw.isEmpty()) return null
  val parts = raw.split(sep)
  return IntArray(parts.size) { i -> parseUnsignedInt(parts[i]) ?: return null }
}

private fun parseOptionalUnsignedInt(raw: String?): Int =
  if (raw.isNullOrEmpty()) ABSENT_INT else parseUnsignedInt(raw) ?: INVALID_INT

private fun parseUnsignedInt(raw: String): Int? =
  if (raw.isNotEmpty() && raw.all { it in '0'..'9' }) raw.toIntOrNull() else null

private fun parseSgrPixelNums(raw: String): IntArray? {
  val parts = if (raw.isNotEmpty()) raw.split(';') else return null
  val cb = if (parts.size == 3) parseUnsignedInt(parts[0]) else null
  val x = if (cb != null) parseSignedInt(parts[1]) else null
  val y = if (x != null) parseSignedInt(parts[2]) else null
  return if (cb != null && x != null && y != null) intArrayOf(cb, x, y) else null
}

private fun parseSignedInt(raw: String): Int? {
  if (raw.isEmpty()) return null
  val start = if (raw[0] == '-') 1 else 0
  if (start >= raw.length) return null
  for (i in start until raw.length) {
    if (raw[i] !in '0'..'9') return null
  }
  return raw.toIntOrNull()
}

private fun isPrintableScalar(cp: Int): Boolean {
  if (cp < 0x20 || cp == 0x7F || cp in 0x80..0x9F) return false
  return Character.isValidCodePoint(cp) &&
    cp !in Character.MIN_SURROGATE.code..Character.MAX_SURROGATE.code
}

private fun mouseButton(code: Int): MouseButton =
  when (code) {
    0 -> MouseButton.LEFT
    1 -> MouseButton.MIDDLE
    2 -> MouseButton.RIGHT
    else -> MouseButton.NONE
  }

private fun emitKey(
  code: KeyCode,
  modifiers: KeyModifiers,
  type: KeyEventType,
  out: MutableList<TerminalEvent>,
) {
  out.add(TerminalEvent.Input(TerminalInputEvent.Key(code, modifiers, type)))
}
