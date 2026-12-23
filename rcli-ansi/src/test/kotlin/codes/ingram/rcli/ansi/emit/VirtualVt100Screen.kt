package codes.ingram.rcli.ansi.emit

import codes.ingram.rcli.ansi.text.UnicodeTextMeasurer
import codes.ingram.rcli.core.surface.UnderlineStyle

/** Lightweight virtual VT100/xterm screen used in tests to replay and verify emitted ANSI bytes. */
internal class VirtualVt100Screen(val columns: Int, val rows: Int, initialRow: Int = 0) {
  init {
    require(columns > 0 && rows > 0) { "Virtual screen must be positive, was ${columns}x$rows" }
    require(initialRow in 0 until rows) { "initialRow must be in 0 until $rows, was $initialRow" }
  }

  data class ScreenCell(
    val grapheme: String = " ",
    val isContinuation: Boolean = false,
    val fg: QuantizedColor = QuantizedColor.Default,
    val bg: QuantizedColor = QuantizedColor.Default,
    val bold: Boolean = false,
    val dim: Boolean = false,
    val italic: Boolean = false,
    val underline: UnderlineStyle = UnderlineStyle.NONE,
    val strikethrough: Boolean = false,
    val reverse: Boolean = false,
  )

  private val grid: Array<ScreenCell> = Array(columns * rows) { ScreenCell() }

  var cursorCol: Int = 0
    private set

  var cursorRow: Int = initialRow
    private set

  var pendingWrap: Boolean = false
    private set

  var fg: QuantizedColor = QuantizedColor.Default
    private set

  var bg: QuantizedColor = QuantizedColor.Default
    private set

  var bold: Boolean = false
    private set

  var dim: Boolean = false
    private set

  var italic: Boolean = false
    private set

  var underline: UnderlineStyle = UnderlineStyle.NONE
    private set

  var strikethrough: Boolean = false
    private set

  var reverse: Boolean = false
    private set

  operator fun get(col: Int, row: Int): ScreenCell = grid[row * columns + col]

  fun feed(ansiStream: String) {
    var i = 0
    while (i < ansiStream.length) {
      when (ansiStream[i]) {
        '\u001b' -> i = parseEscape(ansiStream, i)
        '\r' -> {
          cursorCol = 0
          pendingWrap = false
          i++
        }
        '\n' -> {
          pendingWrap = false
          advanceLine()
          i++
        }
        else -> {
          val nextCtrl = findNextControlIndex(ansiStream, i)
          for (cluster in UnicodeTextMeasurer.graphemes(ansiStream.substring(i, nextCtrl))) {
            writeGrapheme(cluster.text, cluster.displayWidth.coerceIn(1, 2))
          }
          i = nextCtrl
        }
      }
    }
  }

  private fun findNextControlIndex(stream: String, start: Int): Int {
    var idx = start
    while (idx < stream.length) {
      val ch = stream[idx]
      if (ch == '\u001b' || ch == '\r' || ch == '\n') break
      idx++
    }
    return idx
  }

  private fun writeGrapheme(grapheme: String, width: Int) {
    if (pendingWrap) {
      pendingWrap = false
      cursorCol = 0
      advanceLine()
    }
    require(cursorRow in 0 until rows && cursorCol in 0 until columns) {
      "Cursor ($cursorCol, $cursorRow) out of bounds for ${columns}x$rows virtual screen"
    }
    grid[cursorRow * columns + cursorCol] =
      ScreenCell(
        grapheme = grapheme,
        fg = fg,
        bg = bg,
        bold = bold,
        dim = dim,
        italic = italic,
        underline = underline,
        strikethrough = strikethrough,
        reverse = reverse,
      )
    if (width == 2 && cursorCol + 1 < columns) {
      grid[cursorRow * columns + cursorCol + 1] =
        ScreenCell(grapheme = "", isContinuation = true, bg = bg)
    }
    if (cursorCol + width >= columns) {
      cursorCol = columns - 1
      pendingWrap = true
    } else {
      cursorCol += width
    }
  }

  private fun advanceLine() {
    if (cursorRow < rows - 1) {
      cursorRow++
    } else {
      scrollUpOneRow()
    }
  }

  private fun scrollUpOneRow() {
    for (r in 0 until rows - 1) {
      for (c in 0 until columns) {
        grid[r * columns + c] = grid[(r + 1) * columns + c]
      }
    }
    val blank = ScreenCell(grapheme = " ", bg = bg)
    val lastRowOffset = (rows - 1) * columns
    for (c in 0 until columns) {
      grid[lastRowOffset + c] = blank
    }
  }

  private fun parseEscape(stream: String, escIndex: Int): Int {
    require(escIndex + 1 < stream.length && stream[escIndex + 1] == '[') {
      "Unsupported escape sequence at index $escIndex"
    }
    var idx = escIndex + 2
    while (idx < stream.length && stream[idx] !in '@'..'~') idx++
    require(idx < stream.length) { "Unterminated CSI sequence at index $escIndex" }
    applyCsiCommand(stream[idx], stream.substring(escIndex + 2, idx))
    return idx + 1
  }

  private fun applyCsiCommand(finalByte: Char, params: String) {
    val count = (params.toIntOrNull() ?: 1).coerceAtLeast(1)
    when (finalByte) {
      'H' -> {
        pendingWrap = false
        applyCup(params)
      }
      'A' -> {
        pendingWrap = false
        cursorRow = (cursorRow - count).coerceAtLeast(0)
      }
      'B' -> {
        pendingWrap = false
        cursorRow = (cursorRow + count).coerceAtMost(rows - 1)
      }
      'C' -> {
        pendingWrap = false
        cursorCol = (cursorCol + count).coerceAtMost(columns - 1)
      }
      'D' -> {
        pendingWrap = false
        cursorCol = (cursorCol - count).coerceAtLeast(0)
      }
      'm' -> applySgr(params)
      else -> error("Unsupported CSI final byte '$finalByte' in '$params$finalByte'")
    }
  }

  private fun applyCup(params: String) {
    val parts = params.split(';')
    cursorRow = ((parts.getOrNull(0)?.toIntOrNull() ?: 1) - 1).coerceIn(0, rows - 1)
    cursorCol = ((parts.getOrNull(1)?.toIntOrNull() ?: 1) - 1).coerceIn(0, columns - 1)
  }

  private fun applySgr(params: String) {
    if (params.isEmpty()) {
      resetSgr()
      return
    }
    val tokens = params.split(';')
    var i = 0
    while (i < tokens.size) {
      i += applySgrToken(tokens, i)
    }
  }

  private fun applySgrToken(tokens: List<String>, index: Int): Int {
    val token = tokens[index]
    if (token.startsWith("4:")) {
      underline = parseExtendedUnderline(token)
      return 1
    }
    val code = token.toInt()
    if (code == 38 || code == 48) return parseExtendedColor(tokens, index, isBg = code == 48)
    if (!applyAttributeSgrCode(code)) applyBasicColorSgrCode(code)
    return 1
  }

  private fun parseExtendedUnderline(token: String): UnderlineStyle =
    when (token) {
      "4:0" -> UnderlineStyle.NONE
      "4:1" -> UnderlineStyle.SINGLE
      "4:2" -> UnderlineStyle.DOUBLE
      "4:3" -> UnderlineStyle.CURLY
      "4:4" -> UnderlineStyle.DOTTED
      "4:5" -> UnderlineStyle.DASHED
      else -> error("Unsupported underline subparam '$token'")
    }

  private fun applyAttributeSgrCode(code: Int): Boolean {
    when (code) {
      0 -> resetSgr()
      1 -> bold = true
      2 -> dim = true
      3 -> italic = true
      4 -> underline = UnderlineStyle.SINGLE
      7 -> reverse = true
      9 -> strikethrough = true
      22 -> {
        bold = false
        dim = false
      }
      23 -> italic = false
      24 -> underline = UnderlineStyle.NONE
      27 -> reverse = false
      29 -> strikethrough = false
      else -> return false
    }
    return true
  }

  private fun applyBasicColorSgrCode(code: Int) {
    when (code) {
      in 30..37 -> fg = QuantizedColor.Ansi16(code - 30)
      in 90..97 -> fg = QuantizedColor.Ansi16(code - 90 + 8)
      39 -> fg = QuantizedColor.Default
      in 40..47 -> bg = QuantizedColor.Ansi16(code - 40)
      in 100..107 -> bg = QuantizedColor.Ansi16(code - 100 + 8)
      49 -> bg = QuantizedColor.Default
      else -> error("Unsupported SGR code $code")
    }
  }

  private fun parseExtendedColor(tokens: List<String>, index: Int, isBg: Boolean): Int {
    val mode = tokens[index + 1].toInt()
    val (color, consumed) =
      when (mode) {
        5 -> QuantizedColor.Ansi256(tokens[index + 2].toInt()) to 3
        2 ->
          QuantizedColor.TrueColor(
            tokens[index + 2].toInt(),
            tokens[index + 3].toInt(),
            tokens[index + 4].toInt(),
          ) to 5
        else -> error("Unsupported extended color mode $mode")
      }
    if (isBg) bg = color else fg = color
    return consumed
  }

  private fun resetSgr() {
    fg = QuantizedColor.Default
    bg = QuantizedColor.Default
    bold = false
    dim = false
    italic = false
    underline = UnderlineStyle.NONE
    strikethrough = false
    reverse = false
  }
}
