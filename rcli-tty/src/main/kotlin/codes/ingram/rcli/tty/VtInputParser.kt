package codes.ingram.rcli.tty

import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.KeyModifiers
import codes.ingram.rcli.core.events.TerminalInputEvent
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * Stateful, 7-bit-only VT/ANSI byte-stream input parser with strict RFC 3629 UTF-8 decoding, escape
 * disambiguation, bounded bracketed paste buffering, and DoS-safe CSI/control-string framing.
 */
class VtInputParser
internal constructor(
  private val maxPasteBytes: Int,
  private val onCsi: ((Char, String, String, Char, MutableList<TerminalEvent>) -> Unit)?,
  private val onSs3: ((Char, Int, MutableList<TerminalEvent>) -> Unit)?,
) {
  /**
   * Creates a parser with bracketed paste cap [maxPasteBytes] (`> 0`) and optional SGR-Pixels
   * (`?1016h`) mouse coordinate decoding via [sgrPixelsMouse].
   */
  constructor(
    maxPasteBytes: Int = DEFAULT_MAX_PASTE_BYTES,
    sgrPixelsMouse: Boolean = false,
  ) : this(
    maxPasteBytes,
    { prefix, params, intermediates, finalByte, out ->
      VtSequenceDecoder.decodeCsi(prefix, params, intermediates, finalByte, out, sgrPixelsMouse)
    },
    VtSequenceDecoder::decodeSs3,
  )

  init {
    require(maxPasteBytes > 0) { "maxPasteBytes must be > 0, was $maxPasteBytes" }
  }

  private var state = GROUND
  private var utf8Cp = 0
  private var utf8Rem = 0
  private var utf8Min = 0x80
  private var utf8Max = 0xBF
  private var utf8Alt = false

  private var csiPrefix = '\u0000'
  private val csiParams = StringBuilder()
  private val csiIntermediates = StringBuilder()
  private var csiInvalid = false
  private var ss3ModDigit = 0

  private val pasteBuf = ByteArrayOutputStream()
  private var pasteMatchLen = 0
  private var pasteTruncated = false

  /** Whether a bare `ESC` (`0x1B`) byte is awaiting disambiguation or timeout flush. */
  val hasPendingEscape: Boolean
    get() = state == ST_ESC || state == ST_SKIP_ESC_PENDING

  /** Feeds a single unsigned byte (`0..255`), appending any completed events to [out]. */
  fun feed(byte: Int, out: MutableList<TerminalEvent>) {
    require(byte in 0..0xFF) { "byte must be in 0..255, was $byte" }
    when (state) {
      GROUND -> handleGround(byte, out)
      ST_ESC -> handleEsc(byte, out)
      ST_UTF8 -> handleUtf8Byte(byte, out)
      ST_CSI -> handleCsiByte(byte, out)
      ST_SS3 -> handleSs3Byte(byte, out)
      ST_PASTE -> handlePasteByte(byte, out)
      ST_SKIP_OSC -> handleSkipByte(byte, allowBel = true)
      ST_SKIP_STR -> handleSkipByte(byte, allowBel = false)
      ST_SKIP_ESC,
      ST_SKIP_ESC_PENDING -> handleSkipEsc(byte, out)
    }
  }

  /** Feeds [length] bytes from [bytes] starting at [offset] and returns all parsed events. */
  fun feed(
    bytes: ByteArray,
    offset: Int = 0,
    length: Int = bytes.size - offset,
  ): List<TerminalEvent> {
    require(offset >= 0 && length >= 0 && offset <= bytes.size - length) {
      "Invalid range: offset=$offset, length=$length, size=${bytes.size}"
    }
    return buildList {
      for (i in offset until offset + length) feed(bytes[i].toInt() and 0xFF, this)
    }
  }

  /** Emits a standalone [KeyCode.Escape] if an unresolved `0x1B` is pending. */
  fun flushPendingEscape(out: MutableList<TerminalEvent>) {
    if (!hasPendingEscape) return
    state = GROUND
    out.add(keyEvent(KeyCode.Escape))
  }

  /** Flushes pending `ESC` or non-empty bracketed paste content on EOF and resets to ground. */
  fun flushEof(out: MutableList<TerminalEvent>) {
    if (hasPendingEscape) {
      flushPendingEscape(out)
    } else if (state == ST_PASTE) {
      for (i in 0 until pasteMatchLen) appendPasteByte(PASTE_END[i].code)
      if (pasteBuf.size() > 0) {
        decodePasteBytes().takeIf { it.isNotEmpty() }?.let { out.add(TerminalEvent.Paste(it)) }
      }
    }
    reset()
  }

  /** Resets all parser state and internal buffers back to ground state. */
  fun reset() {
    state = GROUND
    csiParams.setLength(0)
    csiIntermediates.setLength(0)
    pasteBuf.reset()
    pasteMatchLen = 0
    pasteTruncated = false
  }

  private fun handleGround(byte: Int, out: MutableList<TerminalEvent>) {
    when {
      byte == ESC -> state = ST_ESC
      byte < 0x80 -> out.add(decodeAsciiKey(byte, alt = false))
      else -> startUtf8(byte, alt = false, out)
    }
  }

  private fun handleEsc(byte: Int, out: MutableList<TerminalEvent>) {
    when (byte) {
      '['.code -> {
        csiPrefix = '\u0000'
        csiParams.setLength(0)
        csiIntermediates.setLength(0)
        csiInvalid = false
        state = ST_CSI
      }
      'O'.code -> {
        ss3ModDigit = 0
        state = ST_SS3
      }
      ']'.code -> state = ST_SKIP_OSC
      'P'.code,
      '_'.code,
      '^'.code,
      'X'.code -> state = ST_SKIP_STR
      ESC -> out.add(keyEvent(KeyCode.Escape))
      else -> {
        state = GROUND
        if (byte < 0x80) out.add(decodeAsciiKey(byte, alt = true)) else startUtf8(byte, true, out)
      }
    }
  }

  private fun startUtf8(byte: Int, alt: Boolean, out: MutableList<TerminalEvent>) {
    val started =
      when (byte) {
        in 0xC2..0xDF -> initUtf8(byte and 0x1F, 1, 0x80, 0xBF, alt)
        0xE0 -> initUtf8(0, 2, 0xA0, 0xBF, alt)
        in 0xE1..0xEC,
        in 0xEE..0xEF -> initUtf8(byte and 0x0F, 2, 0x80, 0xBF, alt)
        0xED -> initUtf8(0x0D, 2, 0x80, 0x9F, alt)
        0xF0 -> initUtf8(0, 3, 0x90, 0xBF, alt)
        in 0xF1..0xF3 -> initUtf8(byte and 0x07, 3, 0x80, 0xBF, alt)
        0xF4 -> initUtf8(0x04, 3, 0x80, 0x8F, alt)
        else -> false
      }
    if (!started && alt) out.add(keyEvent(KeyCode.Escape))
  }

  private fun initUtf8(cp: Int, rem: Int, min: Int, max: Int, alt: Boolean): Boolean {
    utf8Cp = cp
    utf8Rem = rem
    utf8Min = min
    utf8Max = max
    utf8Alt = alt
    state = ST_UTF8
    return true
  }

  private fun handleUtf8Byte(byte: Int, out: MutableList<TerminalEvent>) {
    if (byte !in utf8Min..utf8Max) {
      state = GROUND
      handleGround(byte, out)
      return
    }
    utf8Cp = (utf8Cp shl 6) or (byte and 0x3F)
    utf8Min = 0x80
    utf8Max = 0xBF
    if (--utf8Rem == 0) {
      state = GROUND
      if (utf8Cp >= 0xA0) out.add(keyEvent(KeyCode.Char(utf8Cp), KeyModifiers(alt = utf8Alt)))
    }
  }

  private fun handleCsiByte(byte: Int, out: MutableList<TerminalEvent>) {
    when {
      byte == ESC -> state = ST_ESC
      byte == CAN || byte == SUB -> state = GROUND
      byte == 0x7F -> Unit
      byte >= 0x80 -> csiInvalid = true
      byte < 0x20 -> {
        state = GROUND
        handleGround(byte, out)
      }
      byte in 0x40..0x7E -> finishCsi(byte.toChar(), out)
      else -> appendCsiPayload(byte)
    }
  }

  private fun appendCsiPayload(byte: Int) {
    val len = csiParams.length + csiIntermediates.length + if (csiPrefix != '\u0000') 1 else 0
    if (csiInvalid || len >= MAX_CSI_BYTES) {
      csiInvalid = true
      return
    }
    when (byte) {
      in 0x3C..0x3F -> if (len == 0) csiPrefix = byte.toChar() else csiInvalid = true
      in 0x30..0x3B ->
        if (csiIntermediates.isEmpty()) csiParams.append(byte.toChar()) else csiInvalid = true
      '-'.code ->
        if (csiPrefix == '<' && csiIntermediates.isEmpty()) csiParams.append('-')
        else csiIntermediates.append('-')
      in 0x20..0x2F -> csiIntermediates.append(byte.toChar())
      else -> csiInvalid = true
    }
  }

  private fun finishCsi(finalByte: Char, out: MutableList<TerminalEvent>) {
    state = GROUND
    if (csiInvalid) return
    val params = csiParams.toString()
    val plain = csiPrefix == '\u0000' && csiIntermediates.isEmpty()
    if (plain && finalByte == '~' && params == "200") {
      pasteBuf.reset()
      pasteMatchLen = 0
      pasteTruncated = false
      state = ST_PASTE
    } else {
      onCsi?.invoke(csiPrefix, params, csiIntermediates.toString(), finalByte, out)
    }
  }

  private fun handleSs3Byte(byte: Int, out: MutableList<TerminalEvent>) {
    when {
      byte == ESC -> state = ST_ESC
      byte == CAN || byte == SUB || byte >= 0x7F -> state = GROUND
      byte < 0x20 -> {
        state = GROUND
        handleGround(byte, out)
      }
      ss3ModDigit == 0 && byte in '2'.code..'9'.code -> ss3ModDigit = byte - '0'.code
      else -> {
        state = GROUND
        onSs3?.invoke(byte.toChar(), ss3ModDigit, out)
      }
    }
  }

  private fun handlePasteByte(byte: Int, out: MutableList<TerminalEvent>) {
    if (byte == PASTE_END[pasteMatchLen].code) {
      if (++pasteMatchLen == PASTE_END.length) {
        pasteMatchLen = 0
        state = GROUND
        out.add(TerminalEvent.Paste(decodePasteBytes()))
        pasteBuf.reset()
        pasteTruncated = false
      }
      return
    }
    if (pasteMatchLen > 0) {
      for (i in 0 until pasteMatchLen) appendPasteByte(PASTE_END[i].code)
      pasteMatchLen = 0
      if (byte == ESC) {
        pasteMatchLen = 1
        return
      }
    }
    appendPasteByte(byte)
  }

  private fun appendPasteByte(byte: Int) {
    if (pasteBuf.size() < maxPasteBytes) pasteBuf.write(byte) else pasteTruncated = true
  }

  private fun decodePasteBytes(): String {
    val raw = pasteBuf.toByteArray()
    val validLen = if (pasteTruncated) trimTrailingIncompleteUtf8(raw) else raw.size
    return String(raw, 0, validLen, StandardCharsets.UTF_8)
  }

  private fun handleSkipByte(byte: Int, allowBel: Boolean) {
    val abort = byte == CAN || byte == SUB
    if (byte == ESC) state = ST_SKIP_ESC else if (abort || (allowBel && byte == BEL)) state = GROUND
  }

  private fun handleSkipEsc(byte: Int, out: MutableList<TerminalEvent>) {
    when (byte) {
      '\\'.code,
      CAN,
      SUB -> state = GROUND
      ESC -> state = ST_SKIP_ESC_PENDING
      else -> handleEsc(byte, out)
    }
  }

  companion object {
    /** Maximum parameter/intermediate byte count accepted for a single CSI sequence. */
    const val MAX_CSI_BYTES: Int = 256

    /** Default maximum byte capacity buffered during bracketed paste (`64 KiB`). */
    const val DEFAULT_MAX_PASTE_BYTES: Int = 65_536

    private const val GROUND = 0
    private const val ST_ESC = 1
    private const val ST_UTF8 = 2
    private const val ST_CSI = 3
    private const val ST_SS3 = 4
    private const val ST_PASTE = 5
    private const val ST_SKIP_OSC = 6
    private const val ST_SKIP_STR = 7
    private const val ST_SKIP_ESC = 8
    private const val ST_SKIP_ESC_PENDING = 9
    private const val BEL = 0x07
    private const val CAN = 0x18
    private const val SUB = 0x1A
    private const val ESC = 0x1B
    private const val PASTE_END = "\u001B[201~"

    private fun keyEvent(code: KeyCode, mods: KeyModifiers = KeyModifiers.NONE) =
      TerminalEvent.Input(TerminalInputEvent.Key(code, mods))

    private fun decodeAsciiKey(byte: Int, alt: Boolean): TerminalEvent.Input =
      when (byte) {
        0x08,
        0x7F -> keyEvent(KeyCode.Backspace, KeyModifiers(alt = alt))
        0x09 -> keyEvent(KeyCode.Tab, KeyModifiers(alt = alt))
        0x0A,
        0x0D -> keyEvent(KeyCode.Enter, KeyModifiers(alt = alt))
        0x00 -> keyEvent(KeyCode.Char(' '.code), KeyModifiers(ctrl = true, alt = alt))
        in 0x01..0x1A ->
          keyEvent(KeyCode.Char('a'.code + byte - 1), KeyModifiers(ctrl = true, alt = alt))
        in 0x1C..0x1F -> keyEvent(KeyCode.Char(byte + 0x40), KeyModifiers(ctrl = true, alt = alt))
        else -> keyEvent(KeyCode.Char(byte), KeyModifiers(alt = alt))
      }

    private fun trimTrailingIncompleteUtf8(bytes: ByteArray): Int {
      if (bytes.isEmpty()) return 0
      var idx = bytes.size - 1
      var conts = 0
      while (idx > 0 && conts < 3 && (bytes[idx].toInt() and 0xC0) == 0x80) {
        idx--
        conts++
      }
      val expected =
        when (bytes[idx].toInt() and 0xFF) {
          in 0xC2..0xDF -> 2
          in 0xE0..0xEF -> 3
          in 0xF0..0xF4 -> 4
          else -> 1
        }
      return if (expected > 1 && bytes.size - idx < expected) idx else bytes.size
    }
  }
}
