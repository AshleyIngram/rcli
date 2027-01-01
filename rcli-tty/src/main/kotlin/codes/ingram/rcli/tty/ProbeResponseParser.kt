package codes.ingram.rcli.tty

import codes.ingram.rcli.core.profile.AnsiLevel
import codes.ingram.rcli.core.profile.TerminalTheme

/** 7-bit-only streaming byte parser for batched terminal capability probe responses. */
internal class ProbeResponseParser(private val expectOsc66Cprs: Boolean) {
  private var state = GROUND
  private var csiPrefix = '\u0000'
  private val csiParams = StringBuilder()
  private val csiIntermediates = StringBuilder()
  private var csiInvalid = false
  private val apcBuffer = StringBuilder()
  private var apcOverflow = false
  private var caps = TerminalCapabilities()
  private val cprCols = IntArray(4)
  private var cprCount = 0

  var da1Received: Boolean = false
    private set

  fun feed(byte: Int) {
    when (state) {
      GROUND -> if (byte == ESC) state = ST_ESC
      ST_ESC -> handleEsc(byte)
      ST_CSI -> handleCsiByte(byte)
      ST_APC -> handleStringByte(byte, isApc = true)
      ST_APC_ESC -> handleStringEsc(byte, isApc = true)
      ST_SKIP -> handleStringByte(byte, isApc = false)
      ST_SKIP_ESC -> handleStringEsc(byte, isApc = false)
    }
  }

  fun buildCapabilities(
    ansiLevel: AnsiLevel,
    tmuxPassthrough: Boolean = false,
  ): TerminalCapabilities {
    val ok = expectOsc66Cprs && cprCount == 4
    return caps.copy(
      ansiLevel = ansiLevel,
      kittyTextSizingScale = ok && (cprCols[3] - cprCols[2]) == 2,
      kittyTextSizingWidth = ok && (cprCols[1] - cprCols[0]) == 2,
      tmuxPassthrough = tmuxPassthrough,
    )
  }

  private fun handleEsc(byte: Int) {
    when (byte) {
      '['.code -> {
        csiPrefix = '\u0000'
        csiParams.setLength(0)
        csiIntermediates.setLength(0)
        csiInvalid = false
        state = ST_CSI
      }
      '_'.code -> {
        apcBuffer.setLength(0)
        apcOverflow = false
        state = ST_APC
      }
      ']'.code,
      'P'.code,
      'X'.code,
      '^'.code -> state = ST_SKIP
      ESC -> state = ST_ESC
      else -> state = GROUND
    }
  }

  private fun handleCsiByte(byte: Int) {
    val len = csiParams.length + csiIntermediates.length + if (csiPrefix != '\u0000') 1 else 0
    when {
      byte == ESC -> state = ST_ESC
      byte < 0x20 || byte >= 0x7F -> state = GROUND
      byte in 0x40..0x7E -> {
        if (!csiInvalid) dispatchCsi(byte.toChar())
        state = GROUND
      }
      csiInvalid || len >= MAX_CSI_BYTES -> csiInvalid = true
      else -> appendCsiPayload(byte, len)
    }
  }

  private fun appendCsiPayload(byte: Int, len: Int) {
    when (byte) {
      in 0x3C..0x3F -> if (len == 0) csiPrefix = byte.toChar() else csiInvalid = true
      in 0x30..0x3B ->
        if (csiIntermediates.isEmpty()) csiParams.append(byte.toChar()) else csiInvalid = true
      in 0x20..0x2F -> csiIntermediates.append(byte.toChar())
      else -> csiInvalid = true
    }
  }

  private fun handleStringByte(byte: Int, isApc: Boolean) {
    when (byte) {
      BEL -> {
        if (isApc && !apcOverflow) dispatchApc()
        state = GROUND
      }
      ESC -> state = if (isApc) ST_APC_ESC else ST_SKIP_ESC
      CAN,
      SUB -> state = GROUND
      else -> if (isApc && !apcOverflow) appendApcChar(byte.toChar())
    }
  }

  private fun appendApcChar(ch: Char) {
    if (apcBuffer.length >= MAX_APC_BYTES) apcOverflow = true else apcBuffer.append(ch)
  }

  private fun handleStringEsc(byte: Int, isApc: Boolean) {
    if (byte == '\\'.code) {
      if (isApc && !apcOverflow) dispatchApc()
      state = GROUND
    } else {
      handleEsc(byte)
    }
  }

  private fun dispatchCsi(finalByte: Char) {
    when (finalByte) {
      'c' -> handleDa1()
      't' -> handleWindowOp()
      'y' -> handleDecrpm()
      'n' -> handleColorSchemeDsr()
      'u' -> handleKittyKeyboard()
      'R' -> handleCpr()
    }
  }

  private fun handleDa1() {
    if (csiIntermediates.isNotEmpty()) return
    val p = csiParams.toString()
    if (!p.all { it in '0'..'9' || it == ';' }) return
    if (csiPrefix == '?' || (csiPrefix == '\u0000' && p.any { it in '0'..'9' })) da1Received = true
  }

  private fun handleWindowOp() {
    if (csiPrefix != '\u0000' || csiIntermediates.isNotEmpty()) return
    val (tag, h, w) = parseParams(3) ?: return
    if (tag == 6 && h in 1..512 && w in 1..512) {
      caps = caps.copy(cellPixelWidth = w, cellPixelHeight = h)
    } else if (tag == 4 && h in 1..65_535 && w in 1..65_535) {
      caps = caps.copy(windowPixelWidth = w, windowPixelHeight = h)
    }
  }

  private fun handleDecrpm() {
    if (csiPrefix != '?' || csiIntermediates.toString() != "$") return
    val (mode, status) = parseParams(2) ?: return
    if (status !in 0..4) return
    caps =
      when (mode) {
        1016 -> caps.copy(sgrPixelsMouse = status == 1 || status == 2)
        2026 -> caps.copy(synchronizedOutput = status == 1 || status == 2)
        2031 -> caps.copy(themeEvents = status in 1..3)
        2048 -> caps.copy(inBandResize = status in 1..3)
        else -> caps
      }
  }

  private fun handleColorSchemeDsr() {
    if (csiPrefix != '?' || csiIntermediates.isNotEmpty()) return
    val (tag, polarity) = parseParams(2) ?: return
    if (tag != 997) return
    if (polarity == 1) caps = caps.copy(theme = TerminalTheme.DARK)
    else if (polarity == 2) caps = caps.copy(theme = TerminalTheme.LIGHT)
  }

  private fun handleKittyKeyboard() {
    if (csiPrefix == '?' && csiIntermediates.isEmpty() && parseParams(1) != null) {
      caps = caps.copy(kittyKeyboard = true)
    }
  }

  private fun handleCpr() {
    if (!expectOsc66Cprs || csiPrefix != '\u0000' || csiIntermediates.isNotEmpty()) return
    val (row, col) = parseParams(2) ?: return
    if (row < 1 || col < 1) return
    if (cprCount < 4) cprCols[cprCount] = col
    if (cprCount <= 4) cprCount++
  }

  private fun dispatchApc() {
    if (apcBuffer.isEmpty() || apcBuffer[0] != 'G') return
    val sep = apcBuffer.indexOf(';', startIndex = 1)
    if (sep <= 1 || apcBuffer.substring(sep + 1) != "OK") return
    var idValue: String? = null
    for (entry in apcBuffer.substring(1, sep).split(',')) {
      val eq = entry.indexOf('=')
      if (eq <= 0) return
      if (entry.substring(0, eq) == "i") idValue = entry.substring(eq + 1)
    }
    if (idValue == "31") caps = caps.copy(kittyGraphics = true)
  }

  private fun parseParams(count: Int): IntArray? {
    val parts = csiParams.toString().split(';')
    if (parts.size != count) return null
    return IntArray(count) { i ->
      val s = parts[i]
      if (s.isNotEmpty() && s.all { it in '0'..'9' }) s.toIntOrNull() ?: return null
      else return null
    }
  }

  companion object {
    const val MAX_CSI_BYTES = 256
    const val MAX_APC_BYTES = 1_024
    private const val GROUND = 0
    private const val ST_ESC = 1
    private const val ST_CSI = 2
    private const val ST_APC = 3
    private const val ST_APC_ESC = 4
    private const val ST_SKIP = 5
    private const val ST_SKIP_ESC = 6
    private const val BEL = 0x07
    private const val CAN = 0x18
    private const val SUB = 0x1A
    private const val ESC = 0x1B
  }
}
