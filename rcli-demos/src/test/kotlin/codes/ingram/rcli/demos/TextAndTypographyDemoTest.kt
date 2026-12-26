package codes.ingram.rcli.demos

import codes.ingram.rcli.core.surface.CellAttrs
import codes.ingram.rcli.core.surface.TerminalColor
import codes.ingram.rcli.core.surface.TerminalMetrics
import codes.ingram.rcli.core.surface.UnderlineStyle
import codes.ingram.rcli.demos.catalog.DemoCatalog
import codes.ingram.rcli.demos.pack.AMBER
import codes.ingram.rcli.demos.pack.CYAN
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class TextAndTypographyDemoTest {
  @Test
  fun wrappingAndEllipsisDemo_constrainedWidths_wrapsParagraphTruncatesEllipsisAndAligns() {
    val bytes = DemoCatalog.default.findDemoById("text-wrapping-and-ellipsis")!!.buildDocument()
    val rendered = renderDemo(bytes, TerminalMetrics(columns = 64, rows = 24))
    val grid = rendered.frame.grid
    val allText = grid.allText()

    // Wrapped paragraph spans multiple rows without ellipsis
    val startPos = grid.findTextPosition("RemoteCompose renders")
    val endPos = grid.findTextPosition("bounded boxes.")
    assertThat(startPos).isNotNull()
    assertThat(endPos).isNotNull()
    assertThat(endPos!!.second).isGreaterThan(startPos!!.second)

    // End ellipsis renders U+2026 and drops TAILWORD (negative control)
    val endEllipsisPos = grid.findTextPosition("End ellipsis")
    assertThat(endEllipsisPos).isNotNull()
    val endEllipsisRow = grid.rowText(endEllipsisPos!!.second)
    assertThat(endEllipsisRow).contains("\u2026")
    assertThat(allText).doesNotContain("TAILWORD")

    // Middle ellipsis keeps prefix and suffix around U+2026
    val midPos = grid.findTextPosition("/var/log")
    assertThat(midPos).isNotNull()
    val midRow = grid.rowText(midPos!!.second)
    assertThat(midRow).contains("\u2026")
    assertThat(midRow).contains("session.rc")

    // Alignment progression: left < center < right
    val leftCol = grid.findTextPosition("Left aligned")!!.first
    val centerCol = grid.findTextPosition("Centered text")!!.first
    val rightCol = grid.findTextPosition("Right aligned")!!.first
    assertThat(leftCol).isLessThan(centerCol)
    assertThat(centerCol).isLessThan(rightCol)
  }

  @Test
  fun unicodeAndStylesDemo_wideClustersAndInlineSpans_setsDoubleWidthAndDistinctAttrs() {
    val bytes = DemoCatalog.default.findDemoById("text-unicode-and-styles")!!.buildDocument()
    val rendered = renderDemo(bytes, TerminalMetrics(columns = 80, rows = 24))
    val grid = rendered.frame.grid

    // CJK wide grapheme occupies 2 cells with trailing continuation
    val cjkPos = grid.findTextPosition("日")
    assertThat(cjkPos).isNotNull()
    val cjkCell = grid[cjkPos!!.first, cjkPos.second]
    val cjkCont = grid[cjkPos.first + 1, cjkPos.second]
    assertThat(cjkCell.displayWidth).isEqualTo(2)
    assertThat(cjkCell.isContinuation).isFalse()
    assertThat(cjkCont.isContinuation).isTrue()
    assertThat(cjkCont.displayWidth).isEqualTo(0)

    // Emoji wide grapheme occupies 2 cells with trailing continuation
    val emojiPos = grid.findTextPosition("🚀")
    assertThat(emojiPos).isNotNull()
    assertThat(grid[emojiPos!!.first, emojiPos.second].displayWidth).isEqualTo(2)
    assertThat(grid[emojiPos.first + 1, emojiPos.second].isContinuation).isTrue()

    // Negative control: ASCII character has displayWidth == 1
    val asciiPos = grid.findTextPosition("Rocket")
    assertThat(asciiPos).isNotNull()
    assertThat(grid[asciiPos!!.first, asciiPos.second].displayWidth).isEqualTo(1)
    assertThat(grid[asciiPos.first, asciiPos.second].isContinuation).isFalse()

    // Inline styled spans set distinct SGR attrs & colors
    val boldPos = grid.findTextPosition("Bold")!!
    val italicPos = grid.findTextPosition("Italic")!!
    val underlinePos = grid.findTextPosition("Underline")!!
    val strikePos = grid.findTextPosition("Strike")!!
    val plainPos = grid.findTextPosition("Plain")!!

    assertThat(grid[boldPos.first, boldPos.second].attrs.bold).isTrue()
    assertThat(grid[boldPos.first, boldPos.second].attrs.italic).isFalse()
    assertThat(grid[boldPos.first, boldPos.second].fg).isEqualTo(TerminalColor.Rgb(AMBER))
    assertThat(grid[italicPos.first, italicPos.second].attrs.italic).isTrue()
    assertThat(grid[underlinePos.first, underlinePos.second].attrs.underlineStyle)
      .isEqualTo(UnderlineStyle.SINGLE)
    assertThat(grid[strikePos.first, strikePos.second].attrs.strikethrough).isTrue()
    // Negative control: Plain text carries CellAttrs.NONE
    assertThat(grid[plainPos.first, plainPos.second].attrs).isEqualTo(CellAttrs.NONE)

    // Reusable addTextStyle line rendered cleanly
    val sharedPos = grid.findTextPosition("Shared addTextStyle")!!
    assertThat(grid[sharedPos.first, sharedPos.second].attrs.bold).isTrue()
    assertThat(grid[sharedPos.first, sharedPos.second].fg).isEqualTo(TerminalColor.Rgb(CYAN))
  }
}
