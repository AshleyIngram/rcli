package codes.ingram.rcli.conformance.tier3

import codes.ingram.rcli.ansi.text.UnicodeTextMeasurer
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellAttrs
import codes.ingram.rcli.core.surface.CellGrid
import codes.ingram.rcli.core.surface.CellGridSnapshot
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.UnderlineStyle
import java.util.Collections

/**
 * Strict in-process VT100/ANSI escape sequence parser and screen buffer emulator for Tier 3
 * conformance verification.
 *
 * Maintains a `columns x rows` [CellGrid] (plus an alternate-screen buffer for DEC mode `1049`),
 * cursor coordinates/visibility (`?25h/l`), synchronized-output state (`?2026h/l`), and active SGR
 * state. Strictly validates CSI/SGR/OSC framing and records malformed sequences and out-of-bounds
 * cursor moves while clamping the cursor to valid grid coordinates.
 */
class AnsiVirtualTerminal(val columns: Int, val rows: Int) {
  init {
    require(columns > 0) { "columns must be > 0, was $columns" }
    require(rows > 0) { "rows must be > 0, was $rows" }
    require(columns.toLong() * rows.toLong() <= Int.MAX_VALUE) {
      "terminal size ${columns}x$rows exceeds maximum grid capacity"
    }
  }

  private val mainGrid = CellGrid(columns, rows)
  private val altGrid = CellGrid(columns, rows)
  private val activeGrid: CellGrid
    get() = if (altScreenActive) altGrid else mainGrid

  private val malformedList = ArrayList<String>()
  private val outOfBoundsList = ArrayList<String>()
  private val seqBuf = StringBuilder()

  private var state = ParseState.GROUND
  private var csiPrefix = '\u0000'
  private var csiHasIntermediate = false
  private var pendingWrap = false
  private var sgr = AnsiSgrState()
  private var savedCursor = SavedCursorState()
  private var altSavedCursor = SavedCursorState()

  var cursorCol: Int = 0
    private set

  var cursorRow: Int = 0
    private set

  var cursorVisible: Boolean = true
    private set

  var altScreenActive: Boolean = false
    private set

  var synchronizedOutputActive: Boolean = false
    private set

  val activeFg: TerminalColor
    get() = sgr.fg

  val activeBg: TerminalColor
    get() = sgr.bg

  val activeAttrs: CellAttrs
    get() = sgr.attrs

  val malformedSequences: List<String>
    get() = Collections.unmodifiableList(malformedList.toList())

  val outOfBoundsCursorMoves: List<String>
    get() = Collections.unmodifiableList(outOfBoundsList.toList())

  /** Feeds UTF-8 encoded ANSI [bytes] into the virtual terminal. */
  fun feed(bytes: ByteArray, endOfStream: Boolean = true) =
    feed(bytes.toString(Charsets.UTF_8), endOfStream)

  /** Feeds ANSI [text]; when [endOfStream] is `true`, flags any dangling incomplete sequence. */
  fun feed(text: String, endOfStream: Boolean = true) {
    var i = 0
    while (i < text.length) {
      i = if (state == ParseState.GROUND) consumeGround(text, i) else consumeEscape(text[i], i)
    }
    if (endOfStream) finish()
  }

  /** Flags any unterminated escape sequence as malformed and resets parser state to ground. */
  fun finish() {
    if (state != ParseState.GROUND) {
      malformedList.add("Unterminated ${state.name} sequence: ${escapeForLog(seqBuf.toString())}")
      resetParserState()
    }
  }

  /** Returns the active screen [Cell] at 0-based `(col, row)`. */
  fun cellAt(col: Int, row: Int): Cell = activeGrid[col, row]

  /** Returns the visual text of 0-based [row] with trailing ASCII spaces trimmed. */
  fun rowText(row: Int): String {
    if (row !in 0 until rows) throw IndexOutOfBoundsException("row $row out of bounds ($rows)")
    return buildString(columns) {
        for (col in 0 until columns) {
          val cell = activeGrid[col, row]
          if (!cell.isContinuation) append(cell.grapheme)
        }
      }
      .trimEnd(' ')
  }

  /** Returns all rows joined by `'\n'`, with each row's trailing ASCII spaces trimmed. */
  fun plainText(): String = (0 until rows).joinToString("\n") { rowText(it) }

  /** Returns an immutable [CellGridSnapshot] of the active screen buffer. */
  fun snapshot(): CellGridSnapshot = activeGrid.snapshot()

  private fun consumeGround(text: String, start: Int): Int {
    val ch = text[start]
    if (ch.code < 0x20 || ch.code == 0x7F) {
      handleGroundControl(ch)
      return start + 1
    }
    var end = start
    while (end < text.length && text[end].code >= 0x20 && text[end].code != 0x7F) end++
    for (cluster in UnicodeTextMeasurer.graphemes(text.substring(start, end))) {
      if (cluster.displayWidth > 0) writeGrapheme(cluster.text, cluster.displayWidth)
    }
    return end
  }

  private fun consumeEscape(ch: Char, index: Int): Int {
    when (state) {
      ParseState.ESC -> handleEscByte(ch)
      ParseState.CSI -> handleCsiByte(ch)
      ParseState.OSC -> handleOscByte(ch)
      ParseState.OSC_ESC -> handleOscEscByte(ch)
      ParseState.GROUND -> Unit
    }
    return index + 1
  }

  private fun handleGroundControl(ch: Char) {
    when (ch) {
      '\u001B' -> {
        state = ParseState.ESC
        seqBuf.setLength(0)
        seqBuf.append(ch)
      }
      '\r' -> {
        cursorCol = 0
        pendingWrap = false
      }
      '\n' -> {
        pendingWrap = false
        advanceRow()
      }
      '\b' -> {
        if (cursorCol > 0) cursorCol--
        pendingWrap = false
      }
      '\t' -> {
        cursorCol = (((cursorCol / TAB_STOP) + 1) * TAB_STOP).coerceAtMost(columns - 1)
        pendingWrap = false
      }
      '\u0007' -> Unit
      else -> malformedList.add("Unexpected control char 0x${ch.code.toString(16)}")
    }
  }

  private fun handleEscByte(ch: Char) {
    seqBuf.append(ch)
    when (ch) {
      '[' -> {
        state = ParseState.CSI
        csiPrefix = '\u0000'
        csiHasIntermediate = false
      }
      ']' -> state = ParseState.OSC
      '7' -> {
        savedCursor = SavedCursorState(cursorCol, cursorRow, pendingWrap, sgr)
        resetParserState()
      }
      '8' -> {
        cursorCol = savedCursor.col.coerceIn(0, columns - 1)
        cursorRow = savedCursor.row.coerceIn(0, rows - 1)
        pendingWrap = savedCursor.pendingWrap
        sgr = savedCursor.sgr
        resetParserState()
      }
      'c' -> {
        altScreenActive = false
        mainGrid.reset()
        altGrid.reset()
        cursorCol = 0
        cursorRow = 0
        cursorVisible = true
        synchronizedOutputActive = false
        pendingWrap = false
        sgr = AnsiSgrState()
        resetParserState()
      }
      else -> {
        malformedList.add("Malformed ESC sequence: ${escapeForLog(seqBuf.toString())}")
        resetParserState()
      }
    }
  }

  private fun handleCsiByte(ch: Char) {
    if (seqBuf.length >= MAX_CSI_LENGTH) {
      malformedList.add("CSI sequence exceeds max length: ${escapeForLog(seqBuf.toString())}")
      resetParserState()
      return
    }
    seqBuf.append(ch)
    val code = ch.code
    when {
      code in 0x3C..0x3F && seqBuf.length == 3 && !csiHasIntermediate -> csiPrefix = ch
      code in 0x30..0x3B && !csiHasIntermediate -> Unit
      code in 0x20..0x2F -> csiHasIntermediate = true
      code in 0x40..0x7E -> {
        val raw = seqBuf.toString()
        val prefix = csiPrefix
        val hadInter = csiHasIntermediate
        resetParserState()
        val start = if (prefix == '\u0000') 2 else 3
        dispatchCsi(prefix, hadInter, raw.substring(start, raw.length - 1), ch, raw)
      }
      else -> {
        malformedList.add("Malformed CSI sequence: ${escapeForLog(seqBuf.toString())}")
        resetParserState()
      }
    }
  }

  private fun handleOscByte(ch: Char) {
    when {
      ch == '\u0007' -> {
        val payload = seqBuf.substring(2)
        resetParserState()
        validateOscPayload(payload, malformedList)
      }
      ch == '\u001B' -> state = ParseState.OSC_ESC
      seqBuf.length >= MAX_OSC_LENGTH -> {
        malformedList.add("OSC sequence exceeds max length")
        resetParserState()
      }
      else -> seqBuf.append(ch)
    }
  }

  private fun handleOscEscByte(ch: Char) {
    if (ch == '\\') {
      val payload = seqBuf.substring(2)
      resetParserState()
      validateOscPayload(payload, malformedList)
    } else {
      malformedList.add("Malformed OSC terminator before ESC ${escapeForLog(ch.toString())}")
      resetParserState()
      state = ParseState.ESC
      seqBuf.append('\u001B')
      handleEscByte(ch)
    }
  }

  private fun dispatchCsi(
    prefix: Char,
    hasInter: Boolean,
    params: String,
    finalChar: Char,
    raw: String,
  ) {
    val isDecToggle = prefix == '?' && !hasInter
    if (isDecToggle && (finalChar == 'h' || finalChar == 'l')) {
      handleDecPrivateMode(params, set = finalChar == 'h', raw = raw)
      return
    }
    if (prefix != '\u0000' || hasInter) {
      malformedList.add("Unsupported CSI sequence: ${escapeForLog(raw)}")
      return
    }
    when (finalChar) {
      'm' -> sgr = applySgrSequence(sgr, params, raw, malformedList)
      'H',
      'f' -> handleCup(params, raw)
      'A',
      'B',
      'C',
      'D' -> handleRelativeMove(finalChar, params, raw)
      'G',
      'd' -> handleSingleAxisMove(finalChar, params, raw)
      'J',
      'K' -> handleErase(finalChar, params, raw)
      else -> malformedList.add("Unsupported CSI command '$finalChar': ${escapeForLog(raw)}")
    }
  }

  private fun handleDecPrivateMode(params: String, set: Boolean, raw: String) {
    val modes = parseNonNegativeIntParams(params)
    if (modes == null || modes.isEmpty()) {
      malformedList.add("Malformed DEC private mode: ${escapeForLog(raw)}")
      return
    }
    for (mode in modes) {
      when (mode) {
        25 -> cursorVisible = set
        1049 -> toggleAltScreen(set)
        2026 -> synchronizedOutputActive = set
        in SUPPORTED_NOOP_DEC_MODES -> Unit
        else -> malformedList.add("Unsupported DEC private mode ?$mode: ${escapeForLog(raw)}")
      }
    }
  }

  private fun toggleAltScreen(enable: Boolean) {
    if (enable && !altScreenActive) {
      altSavedCursor = SavedCursorState(cursorCol, cursorRow, pendingWrap, sgr)
      altScreenActive = true
      altGrid.reset()
      cursorCol = 0
      cursorRow = 0
      pendingWrap = false
    } else if (!enable && altScreenActive) {
      altScreenActive = false
      cursorCol = altSavedCursor.col.coerceIn(0, columns - 1)
      cursorRow = altSavedCursor.row.coerceIn(0, rows - 1)
      pendingWrap = altSavedCursor.pendingWrap
    }
  }

  private fun handleCup(params: String, raw: String) {
    val parsed = parseDefaultedParams(params, maxCount = 2)
    if (parsed == null) {
      malformedList.add("Malformed CUP sequence: ${escapeForLog(raw)}")
      return
    }
    val reqRow = (parsed.getOrNull(0) ?: 1).let { if (it == 0) 1 else it }
    val reqCol = (parsed.getOrNull(1) ?: 1).let { if (it == 0) 1 else it }
    if (reqRow !in 1..rows || reqCol !in 1..columns) {
      outOfBoundsList.add("CUP($reqRow,$reqCol) out of bounds for ${columns}x$rows")
    }
    cursorRow = (reqRow - 1).coerceIn(0, rows - 1)
    cursorCol = (reqCol - 1).coerceIn(0, columns - 1)
    pendingWrap = false
  }

  private fun handleRelativeMove(dir: Char, params: String, raw: String) {
    val parsed = parseDefaultedParams(params, maxCount = 1)
    if (parsed == null) {
      malformedList.add("Malformed cursor move: ${escapeForLog(raw)}")
      return
    }
    val n = (parsed.getOrNull(0) ?: 1).let { if (it == 0) 1 else it }
    pendingWrap = false
    when (dir) {
      'A' -> {
        if (cursorRow - n < 0) outOfBoundsList.add("CUU($n) from row $cursorRow")
        cursorRow = (cursorRow - n).coerceAtLeast(0)
      }
      'B' -> {
        if (cursorRow + n >= rows) outOfBoundsList.add("CUD($n) from row $cursorRow")
        cursorRow = (cursorRow + n).coerceAtMost(rows - 1)
      }
      'C' -> {
        if (cursorCol + n >= columns) outOfBoundsList.add("CUF($n) from col $cursorCol")
        cursorCol = (cursorCol + n).coerceAtMost(columns - 1)
      }
      'D' -> {
        if (cursorCol - n < 0) outOfBoundsList.add("CUB($n) from col $cursorCol")
        cursorCol = (cursorCol - n).coerceAtLeast(0)
      }
    }
  }

  private fun handleSingleAxisMove(cmd: Char, params: String, raw: String) {
    val parsed = parseDefaultedParams(params, maxCount = 1)
    if (parsed == null) {
      malformedList.add("Malformed $cmd sequence: ${escapeForLog(raw)}")
      return
    }
    val pos = (parsed.getOrNull(0) ?: 1).let { if (it == 0) 1 else it }
    pendingWrap = false
    if (cmd == 'G') {
      if (pos !in 1..columns) outOfBoundsList.add("CHA($pos) out of bounds ($columns)")
      cursorCol = (pos - 1).coerceIn(0, columns - 1)
    } else {
      if (pos !in 1..rows) outOfBoundsList.add("VPA($pos) out of bounds ($rows)")
      cursorRow = (pos - 1).coerceIn(0, rows - 1)
    }
  }

  private fun handleErase(cmd: Char, params: String, raw: String) {
    val maxMode = if (cmd == 'J') 3 else 2
    val parsed = parseDefaultedParams(params, maxCount = 1)
    val mode = parsed?.getOrNull(0) ?: 0
    if (parsed == null || mode !in 0..maxMode) {
      malformedList.add("Malformed $cmd sequence: ${escapeForLog(raw)}")
      return
    }
    val fill = if (sgr.bg == TerminalColor.Default) Cell.EMPTY else Cell(" ", bg = sgr.bg)
    if (cmd == 'K') eraseLine(activeGrid, cursorRow, cursorCol, mode, fill)
    else eraseDisplay(activeGrid, cursorRow, cursorCol, mode, fill)
  }

  private fun writeGrapheme(grapheme: String, width: Int) {
    if (pendingWrap) {
      cursorCol = 0
      pendingWrap = false
      advanceRow()
    }
    if (width == 2 && cursorCol == columns - 1) {
      if (columns == 1) {
        activeGrid[0, cursorRow] = Cell(" ", sgr.fg, sgr.bg, sgr.attrs)
        pendingWrap = true
        return
      }
      activeGrid[cursorCol, cursorRow] = Cell(" ", sgr.fg, sgr.bg, sgr.attrs)
      cursorCol = 0
      advanceRow()
    }
    activeGrid[cursorCol, cursorRow] =
      Cell(grapheme, sgr.fg, sgr.bg, sgr.attrs, displayWidth = width)
    if (cursorCol + width >= columns) {
      cursorCol = columns - 1
      pendingWrap = true
    } else {
      cursorCol += width
    }
  }

  private fun advanceRow() {
    if (cursorRow < rows - 1) {
      cursorRow++
      return
    }
    val grid = activeGrid
    for (r in 1 until rows) {
      for (c in 0 until columns) {
        val src = grid[c, r]
        if (!src.isContinuation) grid[c, r - 1] = src
      }
    }
    val fill = if (sgr.bg == TerminalColor.Default) Cell.EMPTY else Cell(" ", bg = sgr.bg)
    for (c in 0 until columns) grid[c, rows - 1] = fill
  }

  private fun resetParserState() {
    state = ParseState.GROUND
    seqBuf.setLength(0)
    csiPrefix = '\u0000'
    csiHasIntermediate = false
  }

  private enum class ParseState {
    GROUND,
    ESC,
    CSI,
    OSC,
    OSC_ESC,
  }
}

private data class AnsiSgrState(
  val fg: TerminalColor = TerminalColor.Default,
  val bg: TerminalColor = TerminalColor.Default,
  val attrs: CellAttrs = CellAttrs.NONE,
)

private data class SavedCursorState(
  val col: Int = 0,
  val row: Int = 0,
  val pendingWrap: Boolean = false,
  val sgr: AnsiSgrState = AnsiSgrState(),
)

private const val MAX_CSI_LENGTH = 256
private const val MAX_OSC_LENGTH = 4096
private const val TAB_STOP = 8
private val SUPPORTED_NOOP_DEC_MODES =
  setOf(1, 7, 12, 1000, 1002, 1003, 1004, 1006, 2004, 2031, 2048)
private val CUBE_LEVELS = intArrayOf(0, 95, 135, 175, 215, 255)
private val ANSI16_RGB =
  intArrayOf(
    0x000000,
    0x800000,
    0x008000,
    0x808000,
    0x000080,
    0x800080,
    0x008080,
    0xC0C0C0,
    0x808080,
    0xFF0000,
    0x00FF00,
    0xFFFF00,
    0x0000FF,
    0xFF00FF,
    0x00FFFF,
    0xFFFFFF,
  )

internal fun ansi16Color(index: Int): TerminalColor.Rgb {
  val rgb = ANSI16_RGB[index]
  return TerminalColor.Rgb.of((rgb ushr 16) and 0xFF, (rgb ushr 8) and 0xFF, rgb and 0xFF)
}

internal fun ansi256Color(index: Int): TerminalColor.Rgb =
  when {
    index < 16 -> ansi16Color(index)
    index < 232 -> {
      val v = index - 16
      TerminalColor.Rgb.of(CUBE_LEVELS[v / 36], CUBE_LEVELS[(v / 6) % 6], CUBE_LEVELS[v % 6])
    }
    else -> (8 + 10 * (index - 232)).let { g -> TerminalColor.Rgb.of(g, g, g) }
  }

private fun eraseLine(grid: CellGrid, row: Int, col: Int, mode: Int, fill: Cell) {
  val range =
    when (mode) {
      0 -> col until grid.columns
      1 -> 0..col
      else -> 0 until grid.columns
    }
  for (c in range) grid[c, row] = fill
}

private fun eraseDisplay(grid: CellGrid, row: Int, col: Int, mode: Int, fill: Cell) {
  when (mode) {
    0 -> {
      eraseLine(grid, row, col, 0, fill)
      for (r in row + 1 until grid.rows) eraseLine(grid, r, 0, 2, fill)
    }
    1 -> {
      for (r in 0 until row) eraseLine(grid, r, 0, 2, fill)
      eraseLine(grid, row, col, 1, fill)
    }
    else -> grid.reset(fill)
  }
}

private fun validateOscPayload(payload: String, malformed: MutableList<String>) {
  val sep = payload.indexOf(';')
  val codeStr = if (sep >= 0) payload.substring(0, sep) else payload
  if (codeStr.isEmpty() || codeStr.any { it !in '0'..'9' }) {
    malformed.add("Malformed OSC payload: ${escapeForLog(payload)}")
  }
}

private fun applySgrSequence(
  initial: AnsiSgrState,
  params: String,
  raw: String,
  malformed: MutableList<String>,
): AnsiSgrState {
  if (params.isEmpty()) return AnsiSgrState()
  var state = initial
  val tokens = params.split(';')
  var i = 0
  while (i < tokens.size) {
    val token = tokens[i]
    if (token.contains(':')) {
      val next = applyColonSgr(state, token)
      if (next == null) malformed.add("Malformed SGR: ${escapeForLog(raw)}") else state = next
      i++
      continue
    }
    val code = if (token.isEmpty()) 0 else token.toIntOrNull()
    val step = if (code != null && code >= 0) applySgrCode(state, code, tokens, i) else null
    if (step == null) {
      malformed.add("Malformed SGR token '$token' in ${escapeForLog(raw)}")
      return state
    }
    state = step.first
    i += step.second
  }
  return state
}

private fun applyColonSgr(state: AnsiSgrState, token: String): AnsiSgrState? {
  val parts = token.split(':')
  val head = parts[0].toIntOrNull()
  return when {
    head == 4 && parts.size == 2 ->
      underlineStyleForSubparam(parts[1].toIntOrNull())?.let {
        state.copy(attrs = state.attrs.copy(underlineStyle = it))
      }
    head == 38 || head == 48 || head == 58 ->
      parseColonExtendedColor(parts)?.let { assignExtendedColor(state, head, it) }
    else -> null
  }
}

private fun applySgrCode(
  state: AnsiSgrState,
  code: Int,
  tokens: List<String>,
  index: Int,
): Pair<AnsiSgrState, Int>? =
  if (code == 38 || code == 48 || code == 58) {
    applySemicolonExtendedColor(state, code, tokens, index)
  } else {
    (applySimpleSgrAttr(state, code) ?: applySimpleSgrColor(state, code))?.let { it to 1 }
  }

private fun applySimpleSgrAttr(state: AnsiSgrState, code: Int): AnsiSgrState? =
  when (code) {
    0 -> AnsiSgrState()
    1 -> state.copy(attrs = state.attrs.copy(bold = true))
    2 -> state.copy(attrs = state.attrs.copy(dim = true))
    3 -> state.copy(attrs = state.attrs.copy(italic = true))
    4 -> state.copy(attrs = state.attrs.copy(underlineStyle = UnderlineStyle.SINGLE))
    7 -> state.copy(attrs = state.attrs.copy(reverse = true))
    9 -> state.copy(attrs = state.attrs.copy(strikethrough = true))
    22 -> state.copy(attrs = state.attrs.copy(bold = false, dim = false))
    23 -> state.copy(attrs = state.attrs.copy(italic = false))
    24 -> state.copy(attrs = state.attrs.copy(underlineStyle = UnderlineStyle.NONE))
    27 -> state.copy(attrs = state.attrs.copy(reverse = false))
    29 -> state.copy(attrs = state.attrs.copy(strikethrough = false))
    else -> null
  }

private fun applySimpleSgrColor(state: AnsiSgrState, code: Int): AnsiSgrState? =
  when (code) {
    in 30..37 -> state.copy(fg = ansi16Color(code - 30))
    39 -> state.copy(fg = TerminalColor.Default)
    in 40..47 -> state.copy(bg = ansi16Color(code - 40))
    49 -> state.copy(bg = TerminalColor.Default)
    59 -> state.copy(attrs = state.attrs.copy(underlineColor = TerminalColor.Default))
    in 90..97 -> state.copy(fg = ansi16Color(8 + (code - 90)))
    in 100..107 -> state.copy(bg = ansi16Color(8 + (code - 100)))
    else -> null
  }

private fun applySemicolonExtendedColor(
  state: AnsiSgrState,
  head: Int,
  tokens: List<String>,
  index: Int,
): Pair<AnsiSgrState, Int>? {
  val parsed =
    when (tokens.getOrNull(index + 1)?.toIntOrNull()) {
      5 ->
        tokens
          .getOrNull(index + 2)
          ?.toIntOrNull()
          ?.takeIf { it in 0..255 }
          ?.let { ansi256Color(it) to 3 }
      2 -> parseRgbTriplet(tokens, index + 2)?.let { it to 5 }
      else -> null
    }
  return parsed?.let { (color, count) -> assignExtendedColor(state, head, color) to count }
}

private fun parseColonExtendedColor(parts: List<String>): TerminalColor.Rgb? =
  when (parts.getOrNull(1)?.toIntOrNull()) {
    5 -> parts.getOrNull(2)?.toIntOrNull()?.takeIf { it in 0..255 }?.let(::ansi256Color)
    2 ->
      when (parts.size) {
        5 -> parseRgbTriplet(parts, 2)
        6 -> parseRgbTriplet(parts, 3)
        else -> null
      }
    else -> null
  }

private fun parseRgbTriplet(parts: List<String>, offset: Int): TerminalColor.Rgb? {
  val r = parts.getOrNull(offset)?.toIntOrNull()
  val g = parts.getOrNull(offset + 1)?.toIntOrNull()
  val b = parts.getOrNull(offset + 2)?.toIntOrNull()
  return if (r in 0..255 && g in 0..255 && b in 0..255) TerminalColor.Rgb.of(r!!, g!!, b!!)
  else null
}

private fun assignExtendedColor(state: AnsiSgrState, head: Int, color: TerminalColor) =
  when (head) {
    38 -> state.copy(fg = color)
    48 -> state.copy(bg = color)
    else -> state.copy(attrs = state.attrs.copy(underlineColor = color))
  }

private fun underlineStyleForSubparam(code: Int?): UnderlineStyle? =
  when (code) {
    0 -> UnderlineStyle.NONE
    1 -> UnderlineStyle.SINGLE
    2 -> UnderlineStyle.DOUBLE
    3 -> UnderlineStyle.CURLY
    4 -> UnderlineStyle.DOTTED
    5 -> UnderlineStyle.DASHED
    else -> null
  }

private fun parseNonNegativeIntParams(params: String): List<Int>? {
  if (params.isEmpty()) return emptyList()
  return params.split(';').map { token ->
    val v = token.toIntOrNull()
    if (v == null || v < 0) return null
    v
  }
}

private fun parseDefaultedParams(params: String, maxCount: Int): List<Int>? {
  if (params.isEmpty()) return emptyList()
  val parts = params.split(';')
  if (parts.size > maxCount) return null
  return parts.map { token ->
    val v = if (token.isEmpty()) 0 else token.toIntOrNull()
    if (v == null || v < 0) return null
    v
  }
}

private fun escapeForLog(raw: String): String =
  raw.replace("\u001B", "<ESC>").replace("\u0007", "<BEL>")
