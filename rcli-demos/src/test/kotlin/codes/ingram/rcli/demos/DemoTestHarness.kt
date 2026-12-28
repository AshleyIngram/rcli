package codes.ingram.rcli.demos

import androidx.compose.remote.core.RemoteClock
import codes.ingram.rcli.ansi.StandardTerminalProfile
import codes.ingram.rcli.core.events.HostActionEvent
import codes.ingram.rcli.core.events.KeyCode
import codes.ingram.rcli.core.events.KeyEventType
import codes.ingram.rcli.core.events.KeyModifiers
import codes.ingram.rcli.core.events.PointerKind
import codes.ingram.rcli.core.events.RenderResult
import codes.ingram.rcli.core.events.TerminalInputEvent
import codes.ingram.rcli.core.player.TerminalDocumentPlayer
import codes.ingram.rcli.core.profile.ProfileCompatibilityReport
import codes.ingram.rcli.core.profile.TerminalTheme
import codes.ingram.rcli.core.surface.Cell
import codes.ingram.rcli.core.surface.CellGridSnapshot
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalFrame
import codes.ingram.rcli.core.surface.TerminalMetrics
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/** Deterministic [RemoteClock] fixed at `2025-01-01T00:00:00Z` for headless demo tests. */
internal class DemoTestClock(private var currentMillis: Long = DEFAULT_EPOCH_MILLIS) : RemoteClock {
  private val zone: ZoneId = ZoneOffset.UTC

  override fun millis(): Long = currentMillis

  fun advanceByMillis(deltaMs: Long) {
    require(deltaMs >= 0L) { "deltaMs must be non-negative: $deltaMs" }
    currentMillis += deltaMs
  }

  override fun nanoTime(): Long = currentMillis * 1_000_000L

  override fun getZoneId(): String = zone.id

  override fun snapshot(millis: Long?): RemoteClock.TimeSnapshot {
    val instant = Instant.ofEpochMilli(millis ?: currentMillis)
    val zoned = instant.atZone(zone)
    return object : RemoteClock.TimeSnapshot {
      override fun getMillis(): Long = instant.toEpochMilli()

      override fun getYear(): Int = zoned.year

      override fun getMonth(): Int = zoned.monthValue

      override fun getDayOfMonth(): Int = zoned.dayOfMonth

      override fun getDayOfYear(): Int = zoned.dayOfYear

      override fun getHour(): Int = zoned.hour

      override fun getMinute(): Int = zoned.minute

      override fun getSecond(): Int = zoned.second

      override fun getMillisOfSecond(): Int = zoned.nano / 1_000_000

      override fun getDayOfWeek(): Int = zoned.dayOfWeek.value

      override fun getOffsetSeconds(): Int = zoned.offset.totalSeconds
    }
  }

  companion object {
    const val DEFAULT_EPOCH_MILLIS: Long = 1_735_689_600_000L
  }
}

internal data class RenderedDemoFrame(
  val player: TerminalDocumentPlayer,
  val result: RenderResult,
  val frame: TerminalFrame,
  val layoutTree: String,
  val report: ProfileCompatibilityReport,
)

internal data class ParsedLayoutNode(
  val id: Int,
  val type: String,
  val x: Float,
  val y: Float,
  val w: Float,
  val h: Float,
  val visibility: String,
)

internal fun renderDemo(
  bytes: ByteArray,
  metrics: TerminalMetrics = TerminalMetrics(columns = 80, rows = 24),
  theme: TerminalTheme = TerminalTheme.DARK,
  clock: DemoTestClock = DemoTestClock(),
  onHostAction: (HostActionEvent) -> Unit = {},
): RenderedDemoFrame {
  val player =
    TerminalDocumentPlayer(
      profile = StandardTerminalProfile(),
      clock = clock,
      onHostAction = onHostAction,
    )
  player.setViewport(metrics)
  player.setTheme(theme)
  val report = player.load(bytes)
  val result = player.renderFrame()
  return RenderedDemoFrame(
    player = player,
    result = result,
    frame = result.frame,
    layoutTree = player.dumpLayoutTree(),
    report = report,
  )
}

internal fun argbToRgb(argb: Int): TerminalColor.Rgb = TerminalColor.Rgb(argb)

internal fun CellGridSnapshot.brailleCells(): List<Triple<Int, Int, Cell>> =
  allCells()
    .filter { (_, _, cell) -> cell.grapheme.length == 1 && cell.grapheme[0] in '\u2801'..'\u28FF' }
    .toList()

internal fun TerminalDocumentPlayer.clickCell(column: Int, row: Int): Boolean {
  val down = dispatchPointer(TerminalInputEvent.Pointer(PointerKind.DOWN, column, row))
  val up = dispatchPointer(TerminalInputEvent.Pointer(PointerKind.UP, column, row))
  return down || up
}

internal fun TerminalDocumentPlayer.clickText(grid: CellGridSnapshot, needle: String): Boolean {
  val (col, row) = checkNotNull(grid.findTextPosition(needle)) { "Text not found: '$needle'" }
  return clickCell(col + needle.length / 2, row)
}

internal fun TerminalDocumentPlayer.pressKey(
  code: KeyCode,
  modifiers: KeyModifiers = KeyModifiers.NONE,
  type: KeyEventType = KeyEventType.PRESS,
): Boolean = dispatchKey(TerminalInputEvent.Key(code, modifiers, type))

internal fun CellGridSnapshot.rowText(
  row: Int,
  startCol: Int = 0,
  endCol: Int = columns,
): String = buildString {
  for (col in startCol until endCol) {
    val cell = this@rowText[col, row]
    if (!cell.isContinuation) append(cell.grapheme)
  }
}

internal fun CellGridSnapshot.allText(): String =
  (0 until rows).joinToString("\n") { row -> rowText(row) }

internal fun CellGridSnapshot.findTextPosition(needle: String): Pair<Int, Int>? {
  for (row in 0 until rows) {
    val rowChars = StringBuilder()
    val colOffsets = ArrayList<Int>(columns)
    for (col in 0 until columns) {
      val cell = this[col, row]
      if (cell.isContinuation) continue
      repeat(cell.grapheme.length) { colOffsets.add(col) }
      rowChars.append(cell.grapheme)
    }
    val idx = rowChars.indexOf(needle)
    if (idx >= 0) return colOffsets[idx] to row
  }
  return null
}

internal fun CellGridSnapshot.allCells(): Sequence<Triple<Int, Int, Cell>> = sequence {
  for (row in 0 until rows) {
    for (col in 0 until columns) {
      yield(Triple(col, row, this@allCells[col, row]))
    }
  }
}

internal fun CellGridSnapshot.halfBlockCells(): List<Triple<Int, Int, Cell>> =
  allCells()
    .filter { (_, _, cell) -> cell.grapheme == "\u2580" || cell.grapheme == "\u2584" }
    .toList()

internal fun CellGridSnapshot.cellsInRect(
  leftCol: Int,
  topRow: Int,
  rightCol: Int,
  bottomRow: Int,
): List<Triple<Int, Int, Cell>> {
  val startCol = leftCol.coerceIn(0, columns)
  val endCol = rightCol.coerceIn(0, columns)
  val startRow = topRow.coerceIn(0, rows)
  val endRow = bottomRow.coerceIn(0, rows)
  return buildList {
    for (row in startRow until endRow) {
      for (col in startCol until endCol) add(Triple(col, row, this@cellsInRect[col, row]))
    }
  }
}

private val LAYOUT_LINE_REGEX =
  Regex(
    """^\s*LAYOUT id=(-?\d+) type=(\S+) x=([-\d.]+) y=([-\d.]+) """ +
      """w=([-\d.]+) h=([-\d.]+) vis=(VISIBLE|INVISIBLE|GONE)$""",
  )

internal fun parseLayoutNodes(layoutTree: String): List<ParsedLayoutNode> =
  layoutTree
    .lineSequence()
    .mapNotNull { line ->
      val match = LAYOUT_LINE_REGEX.matchEntire(line) ?: return@mapNotNull null
      ParsedLayoutNode(
        id = match.groupValues[1].toInt(),
        type = match.groupValues[2],
        x = match.groupValues[3].toFloat(),
        y = match.groupValues[4].toFloat(),
        w = match.groupValues[5].toFloat(),
        h = match.groupValues[6].toFloat(),
        visibility = match.groupValues[7],
      )
    }
    .toList()
