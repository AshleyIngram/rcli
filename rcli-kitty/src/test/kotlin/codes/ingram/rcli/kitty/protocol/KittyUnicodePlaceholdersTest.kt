package codes.ingram.rcli.kitty.protocol

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class KittyUnicodePlaceholdersTest {

  @Test
  fun diacriticAt_authoritativeTableAndBounds_isStrictlyAscendingAndMatchesAnchors() {
    assertThat(KittyUnicodePlaceholders.MAX_DIACRITIC_COUNT).isEqualTo(297)
    assertThat(KittyUnicodePlaceholders.diacriticAt(0)).isEqualTo(0x0305)
    assertThat(KittyUnicodePlaceholders.diacriticAt(1)).isEqualTo(0x030D)
    assertThat(KittyUnicodePlaceholders.diacriticAt(2)).isEqualTo(0x030E)
    assertThat(KittyUnicodePlaceholders.diacriticAt(255)).isEqualTo(0xA8E5)
    assertThat(KittyUnicodePlaceholders.diacriticAt(282)).isEqualTo(0xFE26)
    assertThat(KittyUnicodePlaceholders.diacriticAt(283)).isEqualTo(0x10A0F)
    assertThat(KittyUnicodePlaceholders.diacriticAt(296)).isEqualTo(0x1D244)

    var previous = -1
    for (index in 0 until KittyUnicodePlaceholders.MAX_DIACRITIC_COUNT) {
      val codePoint = KittyUnicodePlaceholders.diacriticAt(index)
      assertThat(codePoint).isGreaterThan(previous)
      previous = codePoint
    }

    assertThrows<IllegalArgumentException> { KittyUnicodePlaceholders.diacriticAt(-1) }
    assertThrows<IllegalArgumentException> { KittyUnicodePlaceholders.diacriticAt(297) }
  }

  @Test
  fun encodeCell_24BitImageId_emitsPlaceholderAndRowColDiacriticsOnly() {
    val cell = KittyUnicodePlaceholders.encodeCell(row = 0, col = 1, imageId = 0x00123456)
    val codePoints = cell.codePoints().toArray().toList()

    assertThat(codePoints)
      .containsExactly(KittyUnicodePlaceholders.PLACEHOLDER_CODE_POINT, 0x0305, 0x030D)
      .inOrder()
  }

  @Test
  fun encodeCell_32BitImageId_emitsRowAndColBeforeMsbDiacritic() {
    // 33554474 = 42 + (2 << 24); MSB is 2 -> diacriticAt(2) = 0x030E.
    val cell = KittyUnicodePlaceholders.encodeCell(row = 5, col = 283, imageId = 33_554_474)
    val codePoints = cell.codePoints().toArray().toList()

    assertThat(codePoints)
      .containsExactly(
        KittyUnicodePlaceholders.PLACEHOLDER_CODE_POINT,
        KittyUnicodePlaceholders.diacriticAt(5),
        0x10A0F,
        0x030E,
      )
      .inOrder()
  }

  @Test
  fun encodeRow_placementIdPresent_emitsSeparateForegroundAndUnderlineSgrSequences() {
    // imageId = 0x010203 -> RGB(1, 2, 3); placementId = 0x0A0B0C -> RGB(10, 11, 12).
    val row =
      KittyUnicodePlaceholders.encodeRow(
        row = 0,
        cols = 2,
        imageId = 0x010203,
        placementId = 0x0A0B0C,
        compact = true,
      )

    // Must emit TWO separate SGR sequences (never semicolon-joined 38;2;...;58;2;...).
    assertThat(row).startsWith("\u001b[38;2;1;2;3m\u001b[58;2;10;11;12m")
    assertThat(row).doesNotContain("38;2;1;2;3;58")
    assertThat(row).endsWith("\u001b[39m\u001b[59m")
  }

  @Test
  fun encodeRow_zeroPlacementId_omitsUnderlineSgrAndUnderlineReset() {
    val row =
      KittyUnicodePlaceholders.encodeRow(
        row = 0,
        cols = 2,
        imageId = 0x112233,
        placementId = 0,
        compact = true,
      )

    assertThat(row).startsWith("\u001b[38;2;17;34;51m")
    assertThat(row).doesNotContain("\u001b[58;")
    assertThat(row).endsWith("\u001b[39m")
    assertThat(row).doesNotContain("\u001b[59m")
  }

  @Test
  fun encodeRow_compactVsExplicitMode_controlsTrailingCellDiacritics() {
    val compactRow =
      KittyUnicodePlaceholders.encodeRow(
        row = 2,
        cols = 3,
        imageId = 42,
        startCol = 1,
        compact = true,
      )
    val compactPayload = stripSgr(compactRow).codePoints().toArray().toList()
    assertThat(compactPayload)
      .containsExactly(
        KittyUnicodePlaceholders.PLACEHOLDER_CODE_POINT,
        KittyUnicodePlaceholders.diacriticAt(2),
        KittyUnicodePlaceholders.diacriticAt(1),
        KittyUnicodePlaceholders.PLACEHOLDER_CODE_POINT,
        KittyUnicodePlaceholders.PLACEHOLDER_CODE_POINT,
      )
      .inOrder()

    val explicitRow =
      KittyUnicodePlaceholders.encodeRow(
        row = 2,
        cols = 3,
        imageId = 42,
        startCol = 1,
        compact = false,
      )
    val explicitPayload = stripSgr(explicitRow).codePoints().toArray().toList()
    assertThat(explicitPayload)
      .containsExactly(
        KittyUnicodePlaceholders.PLACEHOLDER_CODE_POINT,
        KittyUnicodePlaceholders.diacriticAt(2),
        KittyUnicodePlaceholders.diacriticAt(1),
        KittyUnicodePlaceholders.PLACEHOLDER_CODE_POINT,
        KittyUnicodePlaceholders.diacriticAt(2),
        KittyUnicodePlaceholders.diacriticAt(2),
        KittyUnicodePlaceholders.PLACEHOLDER_CODE_POINT,
        KittyUnicodePlaceholders.diacriticAt(2),
        KittyUnicodePlaceholders.diacriticAt(3),
      )
      .inOrder()
  }

  @Test
  fun encodeRows_supplementaryDiacriticIndices_encodesValidSurrogatePairs() {
    val cell = KittyUnicodePlaceholders.encodeCell(row = 296, col = 283, imageId = 7)
    val codePoints = cell.codePoints().toArray().toList()

    assertThat(codePoints)
      .containsExactly(KittyUnicodePlaceholders.PLACEHOLDER_CODE_POINT, 0x1D244, 0x10A0F)
      .inOrder()

    val rows = KittyUnicodePlaceholders.encodeRows(cols = 2, rows = 3, imageId = 7, placementId = 1)
    assertThat(rows).hasSize(3)
    assertThat(
        KittyUnicodePlaceholders.encodeGrid(cols = 2, rows = 3, imageId = 7, placementId = 1),
      )
      .isEqualTo(rows.joinToString("\n"))
  }

  @Test
  fun encodeRow_invalidArguments_throwsIllegalArgument() {
    assertThrows<IllegalArgumentException> { KittyUnicodePlaceholders.encodeCell(-1, 0, 1) }
    assertThrows<IllegalArgumentException> { KittyUnicodePlaceholders.encodeCell(297, 0, 1) }
    assertThrows<IllegalArgumentException> { KittyUnicodePlaceholders.encodeCell(0, 297, 1) }
    assertThrows<IllegalArgumentException> { KittyUnicodePlaceholders.encodeCell(0, 0, 0) }
    assertThrows<IllegalArgumentException> { KittyUnicodePlaceholders.encodeRow(0, 0, 1) }
    assertThrows<IllegalArgumentException> {
      KittyUnicodePlaceholders.encodeRow(0, 2, 1, startCol = -1)
    }
    assertThrows<IllegalArgumentException> {
      KittyUnicodePlaceholders.encodeRow(0, 2, 1, startCol = 296)
    }
    assertThrows<IllegalArgumentException> {
      KittyUnicodePlaceholders.encodeRow(0, 2, 1, placementId = -1)
    }
    assertThrows<IllegalArgumentException> {
      KittyUnicodePlaceholders.encodeRow(0, 2, 1, placementId = 0x01000000)
    }
    assertThrows<IllegalArgumentException> { KittyUnicodePlaceholders.encodeRows(2, 0, 1) }
    assertThrows<IllegalArgumentException> { KittyUnicodePlaceholders.encodeRows(2, 298, 1) }
  }

  private fun stripSgr(input: String): String = input.replace(Regex("\u001b\\[[0-9;]*m"), "")
}
